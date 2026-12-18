/*
 * SilentSpot ESP32 Dual-MAX4466 Noise Sensor (Repository Standard Version)
 *
 * Writes to Firestore REST API (`documents:commit`) using the schema read by the Android app:
 *   - studySpaces/{SPACE_ID}          -> noiseLevel, status, threshold, deviceId, isAvailable, lastUpdated
 *   - esp32s/{DEVICE_ID}/logs/log_{N} -> logNumber, noiseLevel, rawVolts, status, connectedNetwork,
 *                                        wifiRssi, uptimeSeconds, ipAddress, timestamp,
 *                                        mic1Db, mic1Volts, mic1Status, mic2Db, mic2Volts, mic2Status, combineMethod
 *
 * Hardware Wiring:
 *   - MAX4466 Mic 1: VCC -> 3.3V, GND -> GND, OUT -> GPIO 35 (ADC1_CH7)
 *   - MAX4466 Mic 2: VCC -> 3.3V, GND -> GND, OUT -> GPIO 34 (ADC1_CH6)
 *
 * Acoustic Calibration & Limitations:
 *   - Two MAX4466 modules rarely share identical factory sensitivity or trimmer gain.
 *     Match both trimmers in a ~35 dB quiet room and calibrate MIC_1_DB_OFFSET and
 *     MIC_2_DB_OFFSET independently against an SPL meter before deployment.
 *   - Linear acoustic energy averaging (10*log10((10^(dB1/10)+10^(dB2/10))/2)) is used
 *     instead of plain arithmetic mean because decibels are logarithmic.
 */

#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <HTTPClient.h>
#include <time.h>
#include <math.h>

// --------------------------------------------------------------------------------------
// WiFi, Device & Firestore Configuration
// --------------------------------------------------------------------------------------
const char* WIFI_SSID     = "YOUR_WIFI_SSID";
const char* WIFI_PASSWORD = "YOUR_WIFI_PASSWORD";

const char* PROJECT_ID    = "silentspot-e15ee";
const char* API_KEY       = "AIzaSyBddLws6B4ZPE-W7Gea8YQeh792pzjKEi8";

const char* DEVICE_ID     = "esp32_sensor_01";
const char* SPACE_ID      = "library_room_1";
const char* SPACE_NAME    = "Library Room 1";
const char* LOCATION      = "2nd Floor, Main Library";
const int   THRESHOLD_DB  = 60;

const int           MIC_1_PIN          = 35;
const int           MIC_2_PIN          = 34;
const unsigned long UPLOAD_INTERVAL_MS = 1000;
const int           SUB_WINDOWS        = 5;
const int           SUB_WINDOW_MS      = 40;

// --------------------------------------------------------------------------------------
// Independent Dual-Mic Calibration & Noise Thresholds
// --------------------------------------------------------------------------------------
const float V_REF_MIC_1   = 0.030f;
const float DB_OFFSET_1   = 35.0f;
const float V_REF_MIC_2   = 0.030f;
const float DB_OFFSET_2   = 35.0f;
const float DB_MIN        = 30.0f;
const float DB_MAX        = 95.0f;

const int   ADC_BIAS_MIN_VALID = 350;
const int   ADC_BIAS_MAX_VALID = 3750;

// Classification thresholds matching Android app Constants.kt
const float QUIET_MAX_DB  = 60.0f;
const float NOISY_MIN_DB  = 70.0f;

unsigned long lastUploadMillis = 0;
long logNumber = 0;

// --------------------------------------------------------------------------------------
// Helper Functions
// --------------------------------------------------------------------------------------
/*
 * PURPOSE: Generates an ISO-8601 UTC timestamp string using ESP32 NTP time.
 * INPUT: None.
 * PROCESS: Reads system UTC time and formats as `YYYY-MM-DDTHH:MM:SSZ`.
 * OUTPUT: Timestamp String for Firestore fields.
 * CALLS: time(), gmtime_r(), strftime().
 */
String isoNow() {
  time_t now;
  time(&now);
  struct tm timeInfo;
  gmtime_r(&now, &timeInfo);
  char buffer[25];
  strftime(buffer, sizeof(buffer), "%Y-%m-%dT%H:%M:%SZ", &timeInfo);
  return String(buffer);
}

/*
 * PURPOSE: Classifies a decibel reading into QUIET, MODERATE, or NOISY.
 * INPUT: `decibels` (float) reading.
 * PROCESS: <= 60.0 -> QUIET, 60.1-69.9 -> MODERATE, >= 70.0 -> NOISY.
 * OUTPUT: C-string status label.
 * CALLS: QUIET_MAX_DB, NOISY_MIN_DB.
 */
const char* classifyNoise(float decibels) {
  if (decibels >= NOISY_MIN_DB) return "NOISY";
  if (decibels > QUIET_MAX_DB) return "MODERATE";
  return "QUIET";
}

/*
 * PURPOSE: Samples one MAX4466 microphone channel and validates sensor connectivity.
 * INPUT: `adcPin`, `quietVoltsRef`, `quietDbRef`, and output references for raw ADC min/max, DC bias, Vpp, dB, and connection flag.
 * PROCESS: Runs `SUB_WINDOWS` sampling windows, checks DC bias mid-rail health, and computes dB SPL using log10 ratio.
 * OUTPUT: Populates all `out*` reference variables.
 * CALLS: analogRead(), millis(), log10f().
 */
void sampleMicrophone(
  int adcPin,
  float quietVoltsRef,
  float quietDbRef,
  int &outMinRaw,
  int &outMaxRaw,
  int &outDcBias,
  float &outVpp,
  float &outDb,
  bool &outIsConnected
) {
  float sumVpp = 0.0f;
  int globalMin = 4095;
  int globalMax = 0;
  long totalSum = 0;
  long totalCount = 0;
  int validWindows = 0;

  for (int window = 0; window < SUB_WINDOWS; window++) {
    unsigned long start = millis();
    int minSample = 4095;
    int maxSample = 0;

    while (millis() - start < (unsigned long)SUB_WINDOW_MS) {
      int sample = analogRead(adcPin);
      if (sample > 0 && sample < 4095) {
        if (sample > maxSample) maxSample = sample;
        if (sample < minSample) minSample = sample;
        totalSum += sample;
        totalCount++;
      }
    }

    if (maxSample >= minSample && maxSample > 0) {
      float windowVpp = ((maxSample - minSample) * 3.3f) / 4095.0f;
      sumVpp += windowVpp;
      validWindows++;
      if (minSample < globalMin) globalMin = minSample;
      if (maxSample > globalMax) globalMax = maxSample;
    }
  }

  outDcBias = (totalCount > 0) ? (int)(totalSum / totalCount) : 0;
  outMinRaw = (globalMin == 4095) ? 0 : globalMin;
  outMaxRaw = globalMax;
  outVpp = (validWindows > 0) ? (sumVpp / (float)validWindows) : 0.0f;

  bool hasSamples = (totalCount > 0) && (validWindows > 0);
  bool biasValid = (outDcBias >= ADC_BIAS_MIN_VALID) && (outDcBias <= ADC_BIAS_MAX_VALID);
  outIsConnected = hasSamples && biasValid;

  if (!outIsConnected) {
    outDb = 0.0f;
    return;
  }

  float db;
  if (outVpp <= quietVoltsRef) {
    db = 32.0f + (outVpp / quietVoltsRef) * 3.0f;
  } else {
    db = 20.0f * log10f(outVpp / quietVoltsRef) + quietDbRef;
  }
  db = constrain(db, DB_MIN, DB_MAX);
  outDb = roundf(db * 10.0f) / 10.0f;
}

/*
 * PURPOSE: Combines Mic 1 and Mic 2 readings via linear acoustic energy spatial averaging.
 * INPUT: Decibels and connection flags for Mic 1 and Mic 2, plus `outMethod` reference.
 * PROCESS: Averages linear acoustic intensities (10^(dB/10)) when both mics are active; falls back to the active sensor if one fails.
 * OUTPUT: Combined dB reading and mode string ("ENERGY_AVG", "MIC1_ONLY", "MIC2_ONLY", or "NONE").
 * CALLS: powf(), log10f().
 */
float combineMicrophones(
  float mic1Db,
  bool mic1Connected,
  float mic2Db,
  bool mic2Connected,
  const char* &outMethod
) {
  if (mic1Connected && mic2Connected) {
    float energy1 = powf(10.0f, mic1Db / 10.0f);
    float energy2 = powf(10.0f, mic2Db / 10.0f);
    float combinedDb = 10.0f * log10f((energy1 + energy2) / 2.0f);
    outMethod = "ENERGY_AVG";
    return roundf(combinedDb * 10.0f) / 10.0f;
  }
  if (mic1Connected) {
    outMethod = "MIC1_ONLY";
    return mic1Db;
  }
  if (mic2Connected) {
    outMethod = "MIC2_ONLY";
    return mic2Db;
  }
  outMethod = "NONE";
  return DB_MIN;
}

// --------------------------------------------------------------------------------------
// Firestore Upload
// --------------------------------------------------------------------------------------
/*
 * PURPOSE: Commits combined study-space status and dual-microphone telemetry to Firestore.
 * INPUT: Combined measurements, individual Mic 1/2 diagnostics, and combine method.
 * PROCESS: Posts one atomic `documents:commit` batch updating `studySpaces/{SPACE_ID}` and creating `esp32s/{DEVICE_ID}/logs/log_{N}`.
 * OUTPUT: Prints commit summary to Serial Monitor.
 * CALLS: WiFiClientSecure, HTTPClient, isoNow().
 */
void uploadDualMicTelemetry(
  float combinedDb,
  float combinedVpp,
  const char* overallStatus,
  float mic1Db,
  float mic1Vpp,
  const char* mic1Status,
  float mic2Db,
  float mic2Vpp,
  const char* mic2Status,
  const char* combineMethod,
  bool anyMicConnected
) {
  logNumber++;
  String timestamp = isoNow();
  bool isAvailable = anyMicConnected && (combinedDb < NOISY_MIN_DB);

  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;
  http.setTimeout(3000);

  String url = String("https://firestore.googleapis.com/v1/projects/") + PROJECT_ID +
               "/databases/(default)/documents:commit?key=" + API_KEY;
  if (!http.begin(client, url)) return;
  http.addHeader("Content-Type", "application/json");

  String spaceDoc = String("projects/") + PROJECT_ID + "/databases/(default)/documents/studySpaces/" + SPACE_ID;
  String logDoc = String("projects/") + PROJECT_ID + "/databases/(default)/documents/esp32s/" + DEVICE_ID + "/logs/log_" + String(logNumber);

  String payload = "{"
    "\"writes\":["
      "{"
        "\"update\":{"
          "\"name\":\"" + spaceDoc + "\","
          "\"fields\":{"
            "\"name\":{\"stringValue\":\"" + String(SPACE_NAME) + "\"},"
            "\"location\":{\"stringValue\":\"" + String(LOCATION) + "\"},"
            "\"noiseLevel\":{\"doubleValue\":" + String(combinedDb, 1) + "},"
            "\"threshold\":{\"integerValue\":\"" + String(THRESHOLD_DB) + "\"},"
            "\"status\":{\"stringValue\":\"" + String(overallStatus) + "\"},"
            "\"deviceId\":{\"stringValue\":\"" + String(DEVICE_ID) + "\"},"
            "\"isAvailable\":{\"booleanValue\":" + String(isAvailable ? "true" : "false") + "},"
            "\"lastUpdated\":{\"timestampValue\":\"" + timestamp + "\"}"
          "}"
        "},"
        "\"updateMask\":{\"fieldPaths\":[\"name\",\"location\",\"noiseLevel\",\"threshold\",\"status\",\"deviceId\",\"isAvailable\",\"lastUpdated\"]}"
      "},"
      "{"
        "\"update\":{"
          "\"name\":\"" + logDoc + "\","
          "\"fields\":{"
            "\"logNumber\":{\"integerValue\":\"" + String(logNumber) + "\"},"
            "\"noiseLevel\":{\"doubleValue\":" + String(combinedDb, 1) + "},"
            "\"rawVolts\":{\"doubleValue\":" + String(combinedVpp, 4) + "},"
            "\"status\":{\"stringValue\":\"" + String(overallStatus) + "\"},"
            "\"connectedNetwork\":{\"stringValue\":\"" + WiFi.SSID() + "\"},"
            "\"wifiRssi\":{\"integerValue\":\"" + String(WiFi.RSSI()) + "\"},"
            "\"uptimeSeconds\":{\"integerValue\":\"" + String(millis() / 1000) + "\"},"
            "\"ipAddress\":{\"stringValue\":\"" + WiFi.localIP().toString() + "\"},"
            "\"timestamp\":{\"timestampValue\":\"" + timestamp + "\"},"
            "\"mic1Db\":{\"doubleValue\":" + String(mic1Db, 1) + "},"
            "\"mic1Volts\":{\"doubleValue\":" + String(mic1Vpp, 4) + "},"
            "\"mic1Status\":{\"stringValue\":\"" + String(mic1Status) + "\"},"
            "\"mic2Db\":{\"doubleValue\":" + String(mic2Db, 1) + "},"
            "\"mic2Volts\":{\"doubleValue\":" + String(mic2Vpp, 4) + "},"
            "\"mic2Status\":{\"stringValue\":\"" + String(mic2Status) + "\"},"
            "\"combineMethod\":{\"stringValue\":\"" + String(combineMethod) + "\"}"
          "}"
        "}"
      "}"
    "]"
  "}";

  int code = http.POST(payload);
  if (code == 200) {
    Serial.printf("[Sync #%ld] Combined: %.1f dB (%s | %s) | M1: %.1f dB (%s) | M2: %.1f dB (%s)\n",
                  logNumber, combinedDb, overallStatus, combineMethod, mic1Db, mic1Status, mic2Db, mic2Status);
  } else {
    Serial.printf("Firestore commit error %d: %s\n", code, http.getString().c_str());
  }
  http.end();
}

void connectWiFi() {
  if (WiFi.status() == WL_CONNECTED) return;
  Serial.print("Connecting to WiFi");
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  while (WiFi.status() != WL_CONNECTED) {
    delay(400);
    Serial.print(".");
  }
  Serial.println("\nConnected: " + WiFi.localIP().toString());
}

void setup() {
  Serial.begin(115200);
  analogReadResolution(12);
  pinMode(MIC_1_PIN, INPUT);
  analogSetPinAttenuation(MIC_1_PIN, ADC_11db);
  pinMode(MIC_2_PIN, INPUT);
  analogSetPinAttenuation(MIC_2_PIN, ADC_11db);

  WiFi.mode(WIFI_STA);
  connectWiFi();
  configTime(0, 0, "pool.ntp.org", "time.google.com");
  while (time(nullptr) < 100000) delay(200);

  logNumber = (long)time(nullptr);
  lastUploadMillis = millis();
}

void loop() {
  connectWiFi();

  if (millis() - lastUploadMillis < UPLOAD_INTERVAL_MS) {
    return;
  }
  lastUploadMillis = millis();

  int mic1Min = 0, mic1Max = 0, mic1Bias = 0;
  float mic1Vpp = 0.0f, mic1Db = 0.0f;
  bool mic1Connected = false;
  sampleMicrophone(MIC_1_PIN, V_REF_MIC_1, DB_OFFSET_1, mic1Min, mic1Max, mic1Bias, mic1Vpp, mic1Db, mic1Connected);
  const char* mic1Status = mic1Connected ? classifyNoise(mic1Db) : "DISCONNECTED";

  int mic2Min = 0, mic2Max = 0, mic2Bias = 0;
  float mic2Vpp = 0.0f, mic2Db = 0.0f;
  bool mic2Connected = false;
  sampleMicrophone(MIC_2_PIN, V_REF_MIC_2, DB_OFFSET_2, mic2Min, mic2Max, mic2Bias, mic2Vpp, mic2Db, mic2Connected);
  const char* mic2Status = mic2Connected ? classifyNoise(mic2Db) : "DISCONNECTED";

  const char* combineMethod = "NONE";
  float combinedDb = combineMicrophones(mic1Db, mic1Connected, mic2Db, mic2Connected, combineMethod);
  bool anyMicConnected = mic1Connected || mic2Connected;
  const char* overallStatus = anyMicConnected ? classifyNoise(combinedDb) : "OFFLINE";
  float combinedVpp = (mic1Vpp > mic2Vpp) ? mic1Vpp : mic2Vpp;

  uploadDualMicTelemetry(
    combinedDb, combinedVpp, overallStatus,
    mic1Db, mic1Vpp, mic1Status,
    mic2Db, mic2Vpp, mic2Status,
    combineMethod, anyMicConnected
  );
}
