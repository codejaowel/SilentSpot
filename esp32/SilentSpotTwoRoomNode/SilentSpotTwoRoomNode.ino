#include <WiFi.h>
#include <WiFiMulti.h>
#include <HTTPClient.h>
#include <WiFiClientSecure.h>
#include <Preferences.h>
#include <math.h>

// Config
const char* DEVICE_1_ID = "esp32_sensor_01";
const char* DEVICE_2_ID = "esp32_sensor_02";

const int   MIC_1_PIN      = 35;
const int   MIC_2_PIN      = 34;
const int   STATUS_LED_PIN = 2;

const unsigned int  SAMPLE_WINDOW_MS       = 30;
const int           SAMPLE_PASSES          = 2;
const unsigned long LOG_INTERVAL_MS        = 500;
const unsigned long PAIR_CHECK_INTERVAL_MS = 3000;

const char* FIREBASE_PROJECT_ID = "silentspot-e15ee";
const char* FIREBASE_API_KEY    = "AIzaSyBddLws6B4ZPE-W7Gea8YQeh792pzjKEi8";

// Calibration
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

String assignedSpaceId1 = "";
String assignedSpaceId2 = "";
unsigned long lastTelemetryTime = 0;
unsigned long lastPairCheckTime = 0;
unsigned long logCounter = 0;

// WiFi setup
void registerWifiNetworks() {
  wifiMulti.addAP("POCO F7", "12345678");
  wifiMulti.addAP("Obtaining_IP_Address_2.4", "bacusmo02");
}

// Firebase pairing calls
void sendDevicePresenceToFirestore(const char* deviceId, const String &spaceId, const char* deviceStatus, int sensorPin) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient https;
  https.setTimeout(3000);

  String url = "https://firestore.googleapis.com/v1/projects/" + String(FIREBASE_PROJECT_ID) +
               "/databases/(default)/documents/esp32s/" + String(deviceId) +
               "?updateMask.fieldPaths=deviceId"
               "&updateMask.fieldPaths=spaceId"
               "&updateMask.fieldPaths=status"
               "&updateMask.fieldPaths=sensorType"
               "&updateMask.fieldPaths=sensorPin"
               "&updateMask.fieldPaths=ipAddress"
               "&updateMask.fieldPaths=wifiRssi"
               "&key=" + String(FIREBASE_API_KEY);

  if (!https.begin(client, url)) {
    Serial.printf("  [Error] HTTPS init failed for %s presence\n", deviceId);
    return;
  }

  https.addHeader("Content-Type", "application/json");
  String payload = "{"
    "\"fields\": {"
      "\"deviceId\": {\"stringValue\": \"" + String(deviceId) + "\"},"
      "\"spaceId\": {\"stringValue\": \"" + spaceId + "\"},"
      "\"status\": {\"stringValue\": \"" + String(deviceStatus) + "\"},"
      "\"sensorType\": {\"stringValue\": \"MAX4466\"},"
      "\"sensorPin\": {\"integerValue\": " + String(sensorPin) + "},"
      "\"ipAddress\": {\"stringValue\": \"" + WiFi.localIP().toString() + "\"},"
      "\"wifiRssi\": {\"integerValue\": " + String(WiFi.RSSI()) + "}"
    "}"
  "}";

  int httpCode = https.PATCH(payload);
  if (httpCode == 200) {
    Serial.printf("  [Presence] %s (D%d) -> %s (spaceId: '%s')\n",
                  deviceId, sensorPin, deviceStatus, spaceId.length() > 0 ? spaceId.c_str() : "none");
  } else {
    Serial.printf("  [Error %d] %s presence failed: %s\n",
                  httpCode, deviceId, https.errorToString(httpCode).c_str());
  }
  https.end();
}

String queryAssignedSpaceIdFromFirestore(const char* deviceId) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient https;
  https.setTimeout(3000);

  String url = "https://firestore.googleapis.com/v1/projects/" + String(FIREBASE_PROJECT_ID) +
               "/databases/(default)/documents:runQuery?key=" + String(FIREBASE_API_KEY);

  if (!https.begin(client, url)) {
    Serial.printf("  [Error] HTTPS init failed for %s lookup\n", deviceId);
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
          "\"value\": {\"stringValue\": \"" + String(deviceId) + "\"}"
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
    Serial.printf("  [Error %d] %s lookup failed: %s\n",
                  httpCode, deviceId, https.errorToString(httpCode).c_str());
  }

  https.end();
  return matchedSpaceId;
}

// Noise math
const char* getNoiseStatusFromDb(double decibels) {
  if (decibels >= NOISY_MIN_DB) return "NOISY";
  if (decibels > QUIET_MAX_DB) return "MODERATE";
  return "QUIET";
}

double convertVppToDecibels(double peakToPeakVolts, double noiseFloorVolts, double dbOffset) {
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

// Mic sampling
void readMicPinToDecibels(
  int adcPin,
  double noiseFloorVolts,
  double dbOffset,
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
  outPeakToPeakVolts = (validPasses > 0) ? (sumVpp / (double)validPasses) : 0.0;

  bool hasSamples = (adcCount > 0) && (validPasses > 0);
  bool biasInMidRailRange = (outDcBiasAdc >= ADC_BIAS_MIN_VALID) && (outDcBiasAdc <= ADC_BIAS_MAX_VALID);
  outIsConnected = hasSamples && biasInMidRailRange;

  if (outIsConnected) {
    outDecibels = convertVppToDecibels(outPeakToPeakVolts, noiseFloorVolts, dbOffset);
  } else {
    outDecibels = 0.0;
  }
}

// Firebase upload calls
String buildFirestoreRoomAndLogJson(
  const char* deviceId,
  const String &spaceId,
  int sensorPin,
  double decibels,
  double rawVolts,
  const char* status,
  bool isConnected,
  unsigned long uptimeSec,
  int rssi,
  const String &ipAddress,
  const String &ssid
) {
  bool isAvailable = isConnected && (decibels < NOISY_MIN_DB);
  String logDocId = "log_" + String(logCounter);
  String spacePath = "projects/" + String(FIREBASE_PROJECT_ID) + "/databases/(default)/documents/studySpaces/" + spaceId;
  String logPath = "projects/" + String(FIREBASE_PROJECT_ID) + "/databases/(default)/documents/esp32s/" + String(deviceId) + "/logs/" + logDocId;

  return "{"
    "\"update\": {"
      "\"name\": \"" + spacePath + "\","
      "\"fields\": {"
        "\"noiseLevel\": {\"doubleValue\": " + String(decibels, 1) + "},"
        "\"status\": {\"stringValue\": \"" + String(status) + "\"},"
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
        "\"noiseLevel\": {\"doubleValue\": " + String(decibels, 1) + "},"
        "\"rawVolts\": {\"doubleValue\": " + String(rawVolts, 4) + "},"
        "\"status\": {\"stringValue\": \"" + String(status) + "\"},"
        "\"sensorPin\": {\"integerValue\": " + String(sensorPin) + "},"
        "\"uptimeSeconds\": {\"integerValue\": " + String(uptimeSec) + "},"
        "\"connectedNetwork\": {\"stringValue\": \"" + ssid + "\"},"
        "\"wifiRssi\": {\"integerValue\": " + String(rssi) + "},"
        "\"ipAddress\": {\"stringValue\": \"" + ipAddress + "\"}"
      "}"
    "}"
  "}";
}

int commitBatchToFirestore(const String &writesJson) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient https;

  String url = "https://firestore.googleapis.com/v1/projects/" + String(FIREBASE_PROJECT_ID) +
               "/databases/(default)/documents:commit?key=" + String(FIREBASE_API_KEY);

  if (!https.begin(client, url)) {
    Serial.println("  [Error] HTTPS connection initiation failed");
    return -1;
  }

  https.addHeader("Content-Type", "application/json");
  String payload = "{\"writes\": [" + writesJson + "]}";
  int httpCode = https.POST(payload);
  https.end();
  return httpCode;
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
  Serial.println("  SilentSpot - ESP32 Two-Room Noise Sensor Node");
  Serial.printf("  Device 1    : %s -> GPIO %d\n", DEVICE_1_ID, MIC_1_PIN);
  Serial.printf("  Device 2    : %s -> GPIO %d\n", DEVICE_2_ID, MIC_2_PIN);
  Serial.printf("  Thresholds  : Quiet <= %.0f | Moderate < %.0f | Noisy >= %.0f dB\n",
                QUIET_MAX_DB, NOISY_MIN_DB, NOISY_MIN_DB);
  Serial.printf("  Last Log #  : %lu\n", logCounter);
  Serial.println("========================================================");

  registerWifiNetworks();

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
    sendDevicePresenceToFirestore(DEVICE_1_ID, "", "UNASSIGNED", MIC_1_PIN);
    sendDevicePresenceToFirestore(DEVICE_2_ID, "", "UNASSIGNED", MIC_2_PIN);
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
  if ((assignedSpaceId1.length() == 0 || assignedSpaceId2.length() == 0) &&
      (currentMillis - lastPairCheckTime >= PAIR_CHECK_INTERVAL_MS)) {
    lastPairCheckTime = currentMillis;

    if (assignedSpaceId1.length() == 0) {
      String found1 = queryAssignedSpaceIdFromFirestore(DEVICE_1_ID);
      if (found1.length() > 0) {
        assignedSpaceId1 = found1;
        Serial.printf("[Paired] %s (D%d) -> studySpaces/%s\n", DEVICE_1_ID, MIC_1_PIN, assignedSpaceId1.c_str());
        sendDevicePresenceToFirestore(DEVICE_1_ID, assignedSpaceId1, "PAIRED", MIC_1_PIN);
      }
    }

    if (assignedSpaceId2.length() == 0) {
      String found2 = queryAssignedSpaceIdFromFirestore(DEVICE_2_ID);
      if (found2.length() > 0) {
        assignedSpaceId2 = found2;
        Serial.printf("[Paired] %s (D%d) -> studySpaces/%s\n", DEVICE_2_ID, MIC_2_PIN, assignedSpaceId2.c_str());
        sendDevicePresenceToFirestore(DEVICE_2_ID, assignedSpaceId2, "PAIRED", MIC_2_PIN);
      }
    }

    if (assignedSpaceId1.length() == 0 && assignedSpaceId2.length() == 0) {
      Serial.printf("Waiting for Admin to add '%s' or '%s' in SilentSpot app...\n", DEVICE_1_ID, DEVICE_2_ID);
    }
  }

  if (assignedSpaceId1.length() == 0 && assignedSpaceId2.length() == 0) {
    return;
  }

  if (currentMillis - lastTelemetryTime < LOG_INTERVAL_MS) {
    return;
  }
  lastTelemetryTime = currentMillis;

  digitalWrite(STATUS_LED_PIN, HIGH);
  logCounter++;
  preferences.putULong("counter", logCounter);

  unsigned long uptimeSec = currentMillis / 1000;
  int rssi = WiFi.RSSI();
  String ipAddress = WiFi.localIP().toString();
  String ssid = WiFi.SSID();
  String writesJson = "";

  // Mic 1 code
  if (assignedSpaceId1.length() > 0) {
    int mic1Bias = 0;
    double mic1Volts = 0.0, mic1Db = 0.0;
    bool mic1Connected = false;
    readMicPinToDecibels(MIC_1_PIN, MIC_1_NOISE_FLOOR_VOLTS, MIC_1_DB_OFFSET, mic1Bias, mic1Volts, mic1Db, mic1Connected);
    const char* mic1Status = mic1Connected ? getNoiseStatusFromDb(mic1Db) : "DISCONNECTED";
    Serial.printf("[#%lu] %s (D%d -> %s): %.1f dB [%s, Vpp=%.3fV, bias=%d]\n",
                  logCounter, DEVICE_1_ID, MIC_1_PIN, assignedSpaceId1.c_str(), mic1Db, mic1Status, mic1Volts, mic1Bias);
    writesJson += buildFirestoreRoomAndLogJson(DEVICE_1_ID, assignedSpaceId1, MIC_1_PIN, mic1Db, mic1Volts, mic1Status, mic1Connected, uptimeSec, rssi, ipAddress, ssid);
  }

  // Mic 2 code
  if (assignedSpaceId2.length() > 0) {
    int mic2Bias = 0;
    double mic2Volts = 0.0, mic2Db = 0.0;
    bool mic2Connected = false;
    readMicPinToDecibels(MIC_2_PIN, MIC_2_NOISE_FLOOR_VOLTS, MIC_2_DB_OFFSET, mic2Bias, mic2Volts, mic2Db, mic2Connected);
    const char* mic2Status = mic2Connected ? getNoiseStatusFromDb(mic2Db) : "DISCONNECTED";
    Serial.printf("[#%lu] %s (D%d -> %s): %.1f dB [%s, Vpp=%.3fV, bias=%d]\n",
                  logCounter, DEVICE_2_ID, MIC_2_PIN, assignedSpaceId2.c_str(), mic2Db, mic2Status, mic2Volts, mic2Bias);
    if (writesJson.length() > 0) writesJson += ",";
    writesJson += buildFirestoreRoomAndLogJson(DEVICE_2_ID, assignedSpaceId2, MIC_2_PIN, mic2Db, mic2Volts, mic2Status, mic2Connected, uptimeSec, rssi, ipAddress, ssid);
  }

  // Firebase commit
  int httpCode = commitBatchToFirestore(writesJson);
  if (httpCode == 404 || httpCode == 400) {
    Serial.printf("  [Unpair Check] Commit returned HTTP %d; verifying active rooms...\n", httpCode);
    if (assignedSpaceId1.length() > 0 && queryAssignedSpaceIdFromFirestore(DEVICE_1_ID).length() == 0) {
      Serial.printf("  [Unpaired] %s room '%s' was deleted.\n", DEVICE_1_ID, assignedSpaceId1.c_str());
      assignedSpaceId1 = "";
      sendDevicePresenceToFirestore(DEVICE_1_ID, "", "UNASSIGNED", MIC_1_PIN);
    }
    if (assignedSpaceId2.length() > 0 && queryAssignedSpaceIdFromFirestore(DEVICE_2_ID).length() == 0) {
      Serial.printf("  [Unpaired] %s room '%s' was deleted.\n", DEVICE_2_ID, assignedSpaceId2.c_str());
      assignedSpaceId2 = "";
      sendDevicePresenceToFirestore(DEVICE_2_ID, "", "UNASSIGNED", MIC_2_PIN);
    }
  } else if (httpCode != 200) {
    Serial.printf("  [Error %d] Firestore commit failed\n", httpCode);
  }

  digitalWrite(STATUS_LED_PIN, LOW);
}
