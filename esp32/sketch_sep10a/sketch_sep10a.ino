/*
 * SilentSpot - ESP32 Dual-MAX4466 Ambient Noise Sensor Firmware (Fast Batch Sync)
 *
 * Hardware Wiring:
 *   - MAX4466 Mic 1: VCC -> 3.3V, GND -> GND, OUT -> GPIO 35 (ADC1_CH7)
 *   - MAX4466 Mic 2: VCC -> 3.3V, GND -> GND, OUT -> GPIO 34 (ADC1_CH6)
 *   - On-board Status LED: GPIO 2
 *
 * Acoustic Calibration & Limitations:
 *   - Each MAX4466 module has a physical onboard gain trimmer potentiometer (25x-125x)
 *     and small component tolerances, so Mic 1 and Mic 2 may not respond identically.
 *   - Calibrate both channels side by side in a quiet room (~35 dB) by tuning the onboard
 *     trimmers and adjusting MIC_1_DB_OFFSET / MIC_2_DB_OFFSET + NOISE_FLOOR_VOLTS against
 *     a reference SPL meter before field deployment.
 *   - Uncalibrated MAX4466 readings approximate relative dB SPL rather than IEC Class-1
 *     laboratory measurements because the electret capsule and 12-bit ESP32 ADC are
 *     non-linear near the noise floor and without frequency (A-weighting) filtering.
 *
 * Why Acoustic Energy Averaging?
 *   - Decibels are logarithmic. Simply adding dB values or taking a plain arithmetic mean
 *     distorts loud spikes. Converting each channel back to linear acoustic power (10^(dB/10)),
 *     averaging power, and converting back to dB yields a physically accurate spatial mean.
 */

#include <WiFi.h>
#include <WiFiMulti.h>
#include <HTTPClient.h>
#include <WiFiClientSecure.h>
#include <Preferences.h>
#include <math.h>

// --------------------------------------------------------------------------------------
// Device & Firestore Configuration
// --------------------------------------------------------------------------------------
const char* DEVICE_ID          = "esp32_sensor_03";
const char* SPACE_ID           = "quiet_room_302";
const char* ROOM_NAME          = "Quiet Room 302";

const int   MIC_1_PIN          = 35;   // ADC1_CH7 (input-only pin)
const int   MIC_2_PIN          = 34;   // ADC1_CH6 (input-only pin)
const int   STATUS_LED_PIN     = 2;

const unsigned int  SAMPLE_WINDOW_MS = 30;
const int           SAMPLE_PASSES    = 2;
const unsigned long LOG_INTERVAL_MS  = 500;
const double        THRESHOLD_DB     = 60.0;

const char* FIREBASE_PROJECT_ID = "silentspot-e15ee";
const char* FIREBASE_API_KEY    = "AIzaSyBddLws6B4ZPE-W7Gea8YQeh792pzjKEi8";

// --------------------------------------------------------------------------------------
// Independent Dual-Microphone Calibration & Noise Thresholds
// --------------------------------------------------------------------------------------
const double DB_VREF                 = 0.005;
const double DB_MIN_LIMIT            = 28.0;
const double DB_MAX_LIMIT            = 95.0;

// Mic 1 calibration constants
const double MIC_1_NOISE_FLOOR_VOLTS = 0.038;
const double MIC_1_DB_OFFSET         = 24.0;

// Mic 2 calibration constants (adjust independently if module gain differs)
const double MIC_2_NOISE_FLOOR_VOLTS = 0.038;
const double MIC_2_DB_OFFSET         = 24.0;

// DC bias validity window for 12-bit ADC (MAX4466 idles near VCC/2 -> ~2048)
const int ADC_BIAS_MIN_VALID = 350;
const int ADC_BIAS_MAX_VALID = 3750;

// Noise classification thresholds matching SilentSpot Android app Constants.kt
const double QUIET_MAX_DB = 60.0;
const double NOISY_MIN_DB = 70.0;

WiFiMulti wifiMulti;
Preferences preferences;

unsigned long lastTelemetryTime = 0;
unsigned long logCounter = 0;

// --------------------------------------------------------------------------------------
// WiFi Setup
// --------------------------------------------------------------------------------------
/*
 * PURPOSE: Registers known Wi-Fi access points for automatic failover connectivity.
 * INPUT: None.
 * PROCESS: Adds configured SSIDs and passwords to `wifiMulti`.
 * OUTPUT: Populates WiFiMulti network list.
 * CALLS: WiFiMulti.addAP().
 */
void setupWifiNetworks() {
  wifiMulti.addAP("POCO F7", "12345678");
  wifiMulti.addAP("Obtaining_IP_Address_2.4", "bacusmo02");
}

// --------------------------------------------------------------------------------------
// Noise Classification & Decibel Conversion
// --------------------------------------------------------------------------------------
/*
 * PURPOSE: Classifies a decibel value using SilentSpot's 3-tier threshold system.
 * INPUT: `decibels` (double) sound level.
 * PROCESS: <= 60.0 -> QUIET, 60.1-69.9 -> MODERATE, >= 70.0 -> NOISY.
 * OUTPUT: C-string status label ("QUIET", "MODERATE", or "NOISY").
 * CALLS: QUIET_MAX_DB, NOISY_MIN_DB constants.
 */
const char* classifyNoiseLevel(double decibels) {
  if (decibels >= NOISY_MIN_DB) return "NOISY";
  if (decibels > QUIET_MAX_DB) return "MODERATE";
  return "QUIET";
}

/*
 * PURPOSE: Converts a MAX4466 peak-to-peak voltage swing into an estimated dB SPL reading.
 * INPUT: `peakToPeakVolts`, `noiseFloorVolts` (idle hum cutoff), and `dbOffset` (per-mic calibration).
 * PROCESS: Maps quiet idle signals smoothly between DB_MIN_LIMIT and 34 dB, and applies 20*log10(Vpp/Vref)+offset above the noise floor.
 * OUTPUT: Clamped decibel estimate between DB_MIN_LIMIT and DB_MAX_LIMIT.
 * CALLS: log10().
 */
double convertVoltageToDecibels(double peakToPeakVolts, double noiseFloorVolts, double dbOffset) {
  double decibels;
  if (peakToPeakVolts <= 0.005) {
    decibels = DB_MIN_LIMIT;
  } else if (peakToPeakVolts <= noiseFloorVolts) {
    decibels = DB_MIN_LIMIT + (34.0 - DB_MIN_LIMIT) * (peakToPeakVolts / noiseFloorVolts);
  } else {
    decibels = (20.0 * log10(peakToPeakVolts / DB_VREF)) + dbOffset;
  }

  if (decibels < DB_MIN_LIMIT) decibels = DB_MIN_LIMIT;
  if (decibels > DB_MAX_LIMIT) decibels = DB_MAX_LIMIT;
  return round(decibels * 10.0) / 10.0;
}

// --------------------------------------------------------------------------------------
// Dual MAX4466 Sampling & Acoustic Energy Combination
// --------------------------------------------------------------------------------------
/*
 * PURPOSE: Samples one MAX4466 analog channel independently and checks sensor health.
 * INPUT: `adcPin`, `noiseFloorVolts`, `dbOffset`, plus output references for raw ADC bounds, DC bias, Vpp, dB, and connection status.
 * PROCESS: Reads `SAMPLE_PASSES` short windows, averages peak-to-peak voltage, checks mid-rail DC bias (detects unplugged wires), and converts Vpp to dB.
 * OUTPUT: Writes measurements and `outIsConnected` into output reference parameters.
 * CALLS: analogRead(), millis(), convertVoltageToDecibels().
 */
void sampleMicrophoneChannel(
  int adcPin,
  double noiseFloorVolts,
  double dbOffset,
  int &outMinAdc,
  int &outMaxAdc,
  int &outDcBiasAdc,
  double &outPeakToPeakVolts,
  double &outDecibels,
  bool &outIsConnected
) {
  int globalMin = 4095;
  int globalMax = 0;
  long adcSum = 0;
  long adcCount = 0;
  double sumVpp = 0.0;
  int validPasses = 0;

  for (int pass = 0; pass < SAMPLE_PASSES; pass++) {
    unsigned long windowStart = millis();
    int passMin = 4095;
    int passMax = 0;

    while (millis() - windowStart < SAMPLE_WINDOW_MS) {
      int sample = analogRead(adcPin);
      if (sample > 0 && sample < 4095) {
        if (sample > passMax) passMax = sample;
        if (sample < passMin) passMin = sample;
        adcSum += sample;
        adcCount++;
      }
    }

    if (passMax >= passMin && passMax > 0) {
      double passVpp = ((double)(passMax - passMin) * 3.3) / 4095.0;
      sumVpp += passVpp;
      validPasses++;
      if (passMin < globalMin) globalMin = passMin;
      if (passMax > globalMax) globalMax = passMax;
    }
  }

  outDcBiasAdc = (adcCount > 0) ? (int)(adcSum / adcCount) : 0;
  outMinAdc = (globalMin == 4095) ? 0 : globalMin;
  outMaxAdc = globalMax;
  outPeakToPeakVolts = (validPasses > 0) ? (sumVpp / (double)validPasses) : 0.0;

  bool hasSamples = (adcCount > 0) && (validPasses > 0);
  bool biasInMidRailRange = (outDcBiasAdc >= ADC_BIAS_MIN_VALID) && (outDcBiasAdc <= ADC_BIAS_MAX_VALID);
  outIsConnected = hasSamples && biasInMidRailRange;

  if (outIsConnected) {
    outDecibels = convertVoltageToDecibels(outPeakToPeakVolts, noiseFloorVolts, dbOffset);
  } else {
    outDecibels = 0.0;
  }
}

/*
 * PURPOSE: Combines readings from two MAX4466 sensors into one representative room noise level.
 * INPUT: Decibels and connection flags for Mic 1 and Mic 2, plus `outCombineMethod` reference.
 * PROCESS: When both mics are connected, averages linear acoustic energy: 10*log10((10^(dB1/10)+10^(dB2/10))/2). Falls back cleanly if one or both mics are disconnected.
 * OUTPUT: Representative ambient noise in dB and sets `outCombineMethod` ("ENERGY_AVG", "MIC1_ONLY", "MIC2_ONLY", or "NONE").
 * CALLS: pow(), log10().
 */
double combineDualMicDecibels(
  double mic1Db,
  bool mic1Connected,
  double mic2Db,
  bool mic2Connected,
  const char* &outCombineMethod
) {
  if (mic1Connected && mic2Connected) {
    double linearPower1 = pow(10.0, mic1Db / 10.0);
    double linearPower2 = pow(10.0, mic2Db / 10.0);
    double averagePower = (linearPower1 + linearPower2) / 2.0;
    double combinedDb = 10.0 * log10(averagePower);
    outCombineMethod = "ENERGY_AVG";
    return round(combinedDb * 10.0) / 10.0;
  }
  if (mic1Connected) {
    outCombineMethod = "MIC1_ONLY";
    return mic1Db;
  }
  if (mic2Connected) {
    outCombineMethod = "MIC2_ONLY";
    return mic2Db;
  }
  outCombineMethod = "NONE";
  return DB_MIN_LIMIT;
}

// --------------------------------------------------------------------------------------
// Firebase Firestore: Atomic Batch Commit (Live Space + Dual-Mic Hardware Log)
// --------------------------------------------------------------------------------------
/*
 * PURPOSE: Writes both the study space summary and detailed dual-mic hardware log in one HTTPS commit.
 * INPUT: Network stats, combined dB, overall status, individual mic readings/volts/statuses, and combine mode.
 * PROCESS: Sends a single JSON payload to Firestore `documents:commit` updating `studySpaces/{SPACE_ID}` and writing `esp32s/{DEVICE_ID}/logs/log_{N}`.
 * OUTPUT: Logs HTTP commit status to Serial Monitor.
 * CALLS: WiFiClientSecure, HTTPClient, Firestore REST `documents:commit`.
 */
void sendTelemetryBatch(
  unsigned long uptimeSec,
  int rssi,
  String ipAddress,
  String ssid,
  double combinedDb,
  double combinedVpp,
  const char* overallStatus,
  double mic1Db,
  double mic1Volts,
  const char* mic1Status,
  double mic2Db,
  double mic2Volts,
  const char* mic2Status,
  const char* combineMethod,
  bool anyMicConnected
) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient https;

  String logDocId = "log_" + String(logCounter);
  String url = "https://firestore.googleapis.com/v1/projects/" + String(FIREBASE_PROJECT_ID) +
               "/databases/(default)/documents:commit?key=" + String(FIREBASE_API_KEY);

  if (!https.begin(client, url)) {
    Serial.println("  [Error] HTTPS connection initiation failed");
    return;
  }

  https.addHeader("Content-Type", "application/json");

  bool isAvailable = anyMicConnected && (combinedDb < NOISY_MIN_DB);
  String spacePath = "projects/" + String(FIREBASE_PROJECT_ID) + "/databases/(default)/documents/studySpaces/" + String(SPACE_ID);
  String logPath = "projects/" + String(FIREBASE_PROJECT_ID) + "/databases/(default)/documents/esp32s/" + String(DEVICE_ID) + "/logs/" + logDocId;

  String payload = "{"
    "\"writes\": ["
      "{"
        "\"update\": {"
          "\"name\": \"" + spacePath + "\","
          "\"fields\": {"
            "\"noiseLevel\": {\"doubleValue\": " + String(combinedDb, 1) + "},"
            "\"status\": {\"stringValue\": \"" + String(overallStatus) + "\"},"
            "\"isAvailable\": {\"booleanValue\": " + String(isAvailable ? "true" : "false") + "}"
          "}"
        "},"
        "\"updateMask\": {"
          "\"fieldPaths\": [\"noiseLevel\", \"status\", \"isAvailable\"]"
        "}"
      "},"
      "{"
        "\"update\": {"
          "\"name\": \"" + logPath + "\","
          "\"fields\": {"
            "\"logNumber\": {\"integerValue\": " + String(logCounter) + "},"
            "\"noiseLevel\": {\"doubleValue\": " + String(combinedDb, 1) + "},"
            "\"rawVolts\": {\"doubleValue\": " + String(combinedVpp, 4) + "},"
            "\"status\": {\"stringValue\": \"" + String(overallStatus) + "\"},"
            "\"uptimeSeconds\": {\"integerValue\": " + String(uptimeSec) + "},"
            "\"connectedNetwork\": {\"stringValue\": \"" + ssid + "\"},"
            "\"wifiRssi\": {\"integerValue\": " + String(rssi) + "},"
            "\"ipAddress\": {\"stringValue\": \"" + ipAddress + "\"},"
            "\"mic1Db\": {\"doubleValue\": " + String(mic1Db, 1) + "},"
            "\"mic1Volts\": {\"doubleValue\": " + String(mic1Volts, 4) + "},"
            "\"mic1Status\": {\"stringValue\": \"" + String(mic1Status) + "\"},"
            "\"mic2Db\": {\"doubleValue\": " + String(mic2Db, 1) + "},"
            "\"mic2Volts\": {\"doubleValue\": " + String(mic2Volts, 4) + "},"
            "\"mic2Status\": {\"stringValue\": \"" + String(mic2Status) + "\"},"
            "\"combineMethod\": {\"stringValue\": \"" + String(combineMethod) + "\"}"
          "}"
        "}"
      "}"
    "]"
  "}";

  int httpCode = https.POST(payload);
  if (httpCode == 200) {
    Serial.printf("  [OK #%lu] Combined: %.1f dB (%s | %s) | Available: %s\n",
                  logCounter, combinedDb, overallStatus, combineMethod, isAvailable ? "YES" : "NO");
  } else {
    Serial.printf("  [Error %d] Firestore commit failed: %s\n", httpCode, https.errorToString(httpCode).c_str());
  }

  https.end();
}

// --------------------------------------------------------------------------------------
// Setup
// --------------------------------------------------------------------------------------
void setup() {
  Serial.begin(115200);
  delay(1000);

  pinMode(STATUS_LED_PIN, OUTPUT);
  digitalWrite(STATUS_LED_PIN, LOW);

  // Configure two independent ADC1 analog pins (12-bit, 0-3.3V attenuation)
  analogReadResolution(12);
  pinMode(MIC_1_PIN, INPUT);
  analogSetPinAttenuation(MIC_1_PIN, ADC_11db);
  pinMode(MIC_2_PIN, INPUT);
  analogSetPinAttenuation(MIC_2_PIN, ADC_11db);

  preferences.begin("silent_spot", false);
  logCounter = preferences.getULong("counter", 0);

  Serial.println("\n========================================================");
  Serial.println("  SilentSpot - ESP32 Dual-MAX4466 Noise Monitor Node");
  Serial.printf("  Device ID   : %s\n", DEVICE_ID);
  Serial.printf("  Study Space : %s (%s)\n", ROOM_NAME, SPACE_ID);
  Serial.printf("  Mic 1 Pin   : GPIO %d (3.3V VCC, GND)\n", MIC_1_PIN);
  Serial.printf("  Mic 2 Pin   : GPIO %d (3.3V VCC, GND)\n", MIC_2_PIN);
  Serial.printf("  Threshold   : Quiet <= %.0f | Moderate < %.0f | Noisy >= %.0f dB\n",
                QUIET_MAX_DB, NOISY_MIN_DB, NOISY_MIN_DB);
  Serial.printf("  Last Log #  : %lu\n", logCounter);
  Serial.println("========================================================");

  setupWifiNetworks();

  Serial.print("Connecting to WiFi...");
  int attempts = 0;
  while (wifiMulti.run() != WL_CONNECTED && attempts < 30) {
    delay(500);
    Serial.print(".");
    digitalWrite(STATUS_LED_PIN, !digitalRead(STATUS_LED_PIN));
    attempts++;
  }

  if (WiFi.status() == WL_CONNECTED) {
    digitalWrite(STATUS_LED_PIN, LOW);
    Serial.printf("\nConnected to: %s | IP: %s | RSSI: %d dBm\n\n",
                  WiFi.SSID().c_str(), WiFi.localIP().toString().c_str(), WiFi.RSSI());
  } else {
    Serial.println("\nWiFi connection timeout. Will retry in loop()...");
  }
}

// --------------------------------------------------------------------------------------
// Main Loop
// --------------------------------------------------------------------------------------
void loop() {
  if (wifiMulti.run() != WL_CONNECTED) {
    Serial.println("WiFi disconnected. Reconnecting...");
    delay(500);
    return;
  }

  unsigned long currentMillis = millis();
  if (currentMillis - lastTelemetryTime < LOG_INTERVAL_MS) {
    return;
  }
  lastTelemetryTime = currentMillis;

  digitalWrite(STATUS_LED_PIN, HIGH);

  // 1. Sample Mic 1 independently (GPIO 35)
  int mic1Min = 0, mic1Max = 0, mic1Bias = 0;
  double mic1Volts = 0.0, mic1Db = 0.0;
  bool mic1Connected = false;
  sampleMicrophoneChannel(
    MIC_1_PIN, MIC_1_NOISE_FLOOR_VOLTS, MIC_1_DB_OFFSET,
    mic1Min, mic1Max, mic1Bias, mic1Volts, mic1Db, mic1Connected
  );
  const char* mic1Status = mic1Connected ? classifyNoiseLevel(mic1Db) : "DISCONNECTED";

  // 2. Sample Mic 2 independently (GPIO 34)
  int mic2Min = 0, mic2Max = 0, mic2Bias = 0;
  double mic2Volts = 0.0, mic2Db = 0.0;
  bool mic2Connected = false;
  sampleMicrophoneChannel(
    MIC_2_PIN, MIC_2_NOISE_FLOOR_VOLTS, MIC_2_DB_OFFSET,
    mic2Min, mic2Max, mic2Bias, mic2Volts, mic2Db, mic2Connected
  );
  const char* mic2Status = mic2Connected ? classifyNoiseLevel(mic2Db) : "DISCONNECTED";

  // 3. Combine both microphones via linear acoustic energy averaging
  const char* combineMethod = "NONE";
  double combinedDb = combineDualMicDecibels(mic1Db, mic1Connected, mic2Db, mic2Connected, combineMethod);
  bool anyMicConnected = mic1Connected || mic2Connected;
  const char* overallStatus = anyMicConnected ? classifyNoiseLevel(combinedDb) : "OFFLINE";
  double combinedVpp = (mic1Volts > mic2Volts) ? mic1Volts : mic2Volts;

  // 4. Persist log sequence counter and publish to Firestore
  logCounter++;
  preferences.putULong("counter", logCounter);

  Serial.printf("\n[Telemetry #%lu] M1(D%d): %.1f dB [%s, Vpp=%.3fV, bias=%d] | M2(D%d): %.1f dB [%s, Vpp=%.3fV, bias=%d]\n",
                logCounter,
                MIC_1_PIN, mic1Db, mic1Status, mic1Volts, mic1Bias,
                MIC_2_PIN, mic2Db, mic2Status, mic2Volts, mic2Bias);

  sendTelemetryBatch(
    currentMillis / 1000,
    WiFi.RSSI(),
    WiFi.localIP().toString(),
    WiFi.SSID(),
    combinedDb,
    combinedVpp,
    overallStatus,
    mic1Db,
    mic1Volts,
    mic1Status,
    mic2Db,
    mic2Volts,
    mic2Status,
    combineMethod,
    anyMicConnected
  );

  digitalWrite(STATUS_LED_PIN, LOW);
}
