#include <WiFi.h>
#include <WiFiMulti.h>
#include <HTTPClient.h>
#include <WiFiClientSecure.h>
#include <Preferences.h>
#include <math.h>

// Config
const char* DEVICE_ID = "esp32_sensor_03";

const int   MIC_1_PIN          = 35;
const int   MIC_2_PIN          = 34;
const int   STATUS_LED_PIN     = 2;

const unsigned int  SAMPLE_WINDOW_MS       = 30;
const int           SAMPLE_PASSES          = 2;
const unsigned long LOG_INTERVAL_MS        = 500;
const unsigned long PAIR_CHECK_INTERVAL_MS = 3000;

const char* FIREBASE_PROJECT_ID = "silentspot-e15ee";
const char* FIREBASE_API_KEY    = "AIzaSyBddLws6B4ZPE-W7Gea8YQeh792pzjKEi8";

// Calibration & thresholds
const double DB_VREF                 = 0.005;
const double DB_MIN_LIMIT            = 28.0;
const double DB_MAX_LIMIT            = 95.0;

const double MIC_1_NOISE_FLOOR_VOLTS = 0.038;
const double MIC_1_DB_OFFSET         = 24.0;

const double MIC_2_NOISE_FLOOR_VOLTS = 0.038;
const double MIC_2_DB_OFFSET         = 24.0;

const int ADC_BIAS_MIN_VALID = 350;
const int ADC_BIAS_MAX_VALID = 3750;

const double QUIET_MAX_DB = 60.0;
const double NOISY_MIN_DB = 70.0;

WiFiMulti wifiMulti;
Preferences preferences;

String assignedSpaceId = "";
unsigned long lastTelemetryTime = 0;
unsigned long lastPairCheckTime = 0;
unsigned long logCounter = 0;

// WiFi setup
void setupWifiNetworks() {
  wifiMulti.addAP("POCO F7", "12345678");
  wifiMulti.addAP("Obtaining_IP_Address_2.4", "bacusmo02");
}

// Firebase pairing calls
void announceDevicePresence(const String &spaceId, const char* deviceStatus) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient https;
  https.setTimeout(3000);

  String url = "https://firestore.googleapis.com/v1/projects/" + String(FIREBASE_PROJECT_ID) +
               "/databases/(default)/documents/esp32s/" + String(DEVICE_ID) +
               "?updateMask.fieldPaths=deviceId"
               "&updateMask.fieldPaths=spaceId"
               "&updateMask.fieldPaths=status"
               "&updateMask.fieldPaths=sensorType"
               "&updateMask.fieldPaths=ipAddress"
               "&updateMask.fieldPaths=wifiRssi"
               "&key=" + String(FIREBASE_API_KEY);

  if (!https.begin(client, url)) {
    Serial.println("  [Error] HTTPS init failed for device presence announcement");
    return;
  }

  https.addHeader("Content-Type", "application/json");
  String payload = "{"
    "\"fields\": {"
      "\"deviceId\": {\"stringValue\": \"" + String(DEVICE_ID) + "\"},"
      "\"spaceId\": {\"stringValue\": \"" + spaceId + "\"},"
      "\"status\": {\"stringValue\": \"" + String(deviceStatus) + "\"},"
      "\"sensorType\": {\"stringValue\": \"DUAL_MAX4466\"},"
      "\"ipAddress\": {\"stringValue\": \"" + WiFi.localIP().toString() + "\"},"
      "\"wifiRssi\": {\"integerValue\": " + String(WiFi.RSSI()) + "}"
    "}"
  "}";

  int httpCode = https.PATCH(payload);
  if (httpCode == 200) {
    Serial.printf("  [Presence] %s -> %s (spaceId: '%s')\n",
                  DEVICE_ID, deviceStatus, spaceId.length() > 0 ? spaceId.c_str() : "none");
  } else {
    Serial.printf("  [Error %d] Presence announce failed: %s\n",
                  httpCode, https.errorToString(httpCode).c_str());
  }
  https.end();
}

String findAssignedStudySpaceId() {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient https;
  https.setTimeout(3000);

  String url = "https://firestore.googleapis.com/v1/projects/" + String(FIREBASE_PROJECT_ID) +
               "/databases/(default)/documents:runQuery?key=" + String(FIREBASE_API_KEY);

  if (!https.begin(client, url)) {
    Serial.println("  [Error] HTTPS init failed for study space lookup");
    return "";
  }

  https.addHeader("Content-Type", "application/json");
  String queryJson = "{"
    "\"structuredQuery\": {"
      "\"from\": [{\"collectionId\": \"studySpaces\"}],"
      "\"where\": {"
        "\"fieldFilter\": {"
          "\"field\": {\"fieldPath\": \"deviceId\"},"
          "\"op\": \"EQUAL\","
          "\"value\": {\"stringValue\": \"" + String(DEVICE_ID) + "\"}"
        "}"
      "},"
      "\"limit\": 1"
    "}"
  "}";

  int httpCode = https.POST(queryJson);
  String matchedSpaceId = "";

  if (httpCode == 200) {
    String response = https.getString();
    String marker = "/documents/studySpaces/";
    int startIdx = response.indexOf(marker);
    if (startIdx != -1) {
      int idStart = startIdx + marker.length();
      int idEnd = response.indexOf('"', idStart);
      if (idEnd > idStart) {
        matchedSpaceId = response.substring(idStart, idEnd);
      }
    }
  } else {
    Serial.printf("  [Error %d] Space lookup failed: %s\n",
                  httpCode, https.errorToString(httpCode).c_str());
  }

  https.end();
  return matchedSpaceId;
}

// Noise classification & dB math
const char* classifyNoiseLevel(double decibels) {
  if (decibels >= NOISY_MIN_DB) return "NOISY";
  if (decibels > QUIET_MAX_DB) return "MODERATE";
  return "QUIET";
}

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

// Mic sampling & dual-mic combine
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

// Firebase telemetry upload
bool sendTelemetryBatch(
  const String &spaceId,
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
    return true;
  }

  https.addHeader("Content-Type", "application/json");

  bool isAvailable = anyMicConnected && (combinedDb < NOISY_MIN_DB);
  String spacePath = "projects/" + String(FIREBASE_PROJECT_ID) + "/databases/(default)/documents/studySpaces/" + spaceId;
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
        "},"
        "\"currentDocument\": {\"exists\": true}"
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
  bool stillPaired = true;

  if (httpCode == 200) {
    Serial.printf("  [OK #%lu] Room: %s | Combined: %.1f dB (%s | %s) | Available: %s\n",
                  logCounter, spaceId.c_str(), combinedDb, overallStatus, combineMethod, isAvailable ? "YES" : "NO");
  } else if (httpCode == 404 || httpCode == 400) {
    Serial.printf("  [Unpaired] Study space '%s' no longer exists (HTTP %d). Waiting for Admin...\n",
                  spaceId.c_str(), httpCode);
    stillPaired = false;
  } else {
    Serial.printf("  [Error %d] Firestore commit failed: %s\n", httpCode, https.errorToString(httpCode).c_str());
  }

  https.end();
  return stillPaired;
}

// Setup
void setup() {
  Serial.begin(115200);
  delay(1000);

  pinMode(STATUS_LED_PIN, OUTPUT);
  digitalWrite(STATUS_LED_PIN, LOW);

  analogReadResolution(12);
  pinMode(MIC_1_PIN, INPUT);
  analogSetPinAttenuation(MIC_1_PIN, ADC_11db);
  pinMode(MIC_2_PIN, INPUT);
  analogSetPinAttenuation(MIC_2_PIN, ADC_11db);

  preferences.begin("silent_spot", false);
  logCounter = preferences.getULong("counter", 0);

  Serial.println("\n========================================================");
  Serial.println("  SilentSpot - ESP32 Dual-MAX4466 Admin-Paired Node");
  Serial.printf("  Device ID   : %s\n", DEVICE_ID);
  Serial.println("  Space Link  : Dynamic (assigned by Admin in app)");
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
    announceDevicePresence("", "UNASSIGNED");
  } else {
    Serial.println("\nWiFi connection timeout. Will retry in loop()...");
  }
}

// Main loop
void loop() {
  if (wifiMulti.run() != WL_CONNECTED) {
    Serial.println("WiFi disconnected. Reconnecting...");
    delay(500);
    return;
  }

  unsigned long currentMillis = millis();

  // Pairing check
  if (assignedSpaceId.length() == 0) {
    if (currentMillis - lastPairCheckTime >= PAIR_CHECK_INTERVAL_MS) {
      lastPairCheckTime = currentMillis;
      String foundSpaceId = findAssignedStudySpaceId();
      if (foundSpaceId.length() > 0) {
        assignedSpaceId = foundSpaceId;
        Serial.printf("\n[Paired] Assigned by Admin to studySpaces/%s\n", assignedSpaceId.c_str());
        announceDevicePresence(assignedSpaceId, "PAIRED");
      } else {
        Serial.printf("Waiting for Admin to add device '%s' in SilentSpot app...\n", DEVICE_ID);
      }
    }
    return;
  }

  if (currentMillis - lastTelemetryTime < LOG_INTERVAL_MS) {
    return;
  }
  lastTelemetryTime = currentMillis;

  digitalWrite(STATUS_LED_PIN, HIGH);

  // Mic 1
  int mic1Min = 0, mic1Max = 0, mic1Bias = 0;
  double mic1Volts = 0.0, mic1Db = 0.0;
  bool mic1Connected = false;
  sampleMicrophoneChannel(
    MIC_1_PIN, MIC_1_NOISE_FLOOR_VOLTS, MIC_1_DB_OFFSET,
    mic1Min, mic1Max, mic1Bias, mic1Volts, mic1Db, mic1Connected
  );
  const char* mic1Status = mic1Connected ? classifyNoiseLevel(mic1Db) : "DISCONNECTED";

  // Mic 2
  int mic2Min = 0, mic2Max = 0, mic2Bias = 0;
  double mic2Volts = 0.0, mic2Db = 0.0;
  bool mic2Connected = false;
  sampleMicrophoneChannel(
    MIC_2_PIN, MIC_2_NOISE_FLOOR_VOLTS, MIC_2_DB_OFFSET,
    mic2Min, mic2Max, mic2Bias, mic2Volts, mic2Db, mic2Connected
  );
  const char* mic2Status = mic2Connected ? classifyNoiseLevel(mic2Db) : "DISCONNECTED";

  // Combine & upload
  const char* combineMethod = "NONE";
  double combinedDb = combineDualMicDecibels(mic1Db, mic1Connected, mic2Db, mic2Connected, combineMethod);
  bool anyMicConnected = mic1Connected || mic2Connected;
  const char* overallStatus = anyMicConnected ? classifyNoiseLevel(combinedDb) : "OFFLINE";
  double combinedVpp = (mic1Volts > mic2Volts) ? mic1Volts : mic2Volts;

  logCounter++;
  preferences.putULong("counter", logCounter);

  Serial.printf("\n[Telemetry #%lu] M1(D%d): %.1f dB [%s, Vpp=%.3fV, bias=%d] | M2(D%d): %.1f dB [%s, Vpp=%.3fV, bias=%d]\n",
                logCounter,
                MIC_1_PIN, mic1Db, mic1Status, mic1Volts, mic1Bias,
                MIC_2_PIN, mic2Db, mic2Status, mic2Volts, mic2Bias);

  bool stillPaired = sendTelemetryBatch(
    assignedSpaceId,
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

  if (!stillPaired) {
    assignedSpaceId = "";
    lastPairCheckTime = currentMillis;
    announceDevicePresence("", "UNASSIGNED");
  }

  digitalWrite(STATUS_LED_PIN, LOW);
}
