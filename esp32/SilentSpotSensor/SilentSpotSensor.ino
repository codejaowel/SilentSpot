#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <HTTPClient.h>
#include <time.h>
#include <math.h>

// Config
const char* WIFI_SSID     = "YOUR_WIFI_SSID";
const char* WIFI_PASSWORD = "YOUR_WIFI_PASSWORD";

const char* PROJECT_ID    = "silentspot-e15ee";
const char* API_KEY       = "AIzaSyBddLws6B4ZPE-W7Gea8YQeh792pzjKEi8";

const char* DEVICE_1_ID   = "esp32_sensor_01";
const char* DEVICE_2_ID   = "esp32_sensor_02";

const int           MIC_1_PIN              = 35;
const int           MIC_2_PIN              = 34;
const unsigned long UPLOAD_INTERVAL_MS     = 1000;
const unsigned long PAIR_CHECK_INTERVAL_MS = 3000;
const int           SUB_WINDOWS            = 5;
const int           SUB_WINDOW_MS          = 40;

// Calibration
const float V_REF_MIC_1   = 0.030f;
const float DB_OFFSET_1   = 35.0f;
const float V_REF_MIC_2   = 0.030f;
const float DB_OFFSET_2   = 35.0f;
const float DB_MIN        = 30.0f;
const float DB_MAX        = 95.0f;

const int   ADC_BIAS_MIN_VALID = 350;
const int   ADC_BIAS_MAX_VALID = 3750;

const float QUIET_MAX_DB  = 60.0f;
const float NOISY_MIN_DB  = 70.0f;

String assignedSpaceId1 = "";
String assignedSpaceId2 = "";
unsigned long lastUploadMillis = 0;
unsigned long lastPairCheckMillis = 0;
long logNumber = 0;

// Noise math
String getUtcTimestampString() {
  time_t now;
  time(&now);
  struct tm timeInfo;
  gmtime_r(&now, &timeInfo);
  char buffer[25];
  strftime(buffer, sizeof(buffer), "%Y-%m-%dT%H:%M:%SZ", &timeInfo);
  return String(buffer);
}

const char* getNoiseStatusFromDb(float decibels) {
  if (decibels >= NOISY_MIN_DB) return "NOISY";
  if (decibels > QUIET_MAX_DB) return "MODERATE";
  return "QUIET";
}

// Firebase pairing calls
void sendDevicePresenceToFirestore(const char* deviceId, const String &spaceId, const char* deviceStatus, int sensorPin) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;
  http.setTimeout(3000);

  String url = String("https://firestore.googleapis.com/v1/projects/") + PROJECT_ID +
               "/databases/(default)/documents/esp32s/" + deviceId +
               "?updateMask.fieldPaths=deviceId"
               "&updateMask.fieldPaths=spaceId"
               "&updateMask.fieldPaths=status"
               "&updateMask.fieldPaths=sensorType"
               "&updateMask.fieldPaths=sensorPin"
               "&updateMask.fieldPaths=ipAddress"
               "&updateMask.fieldPaths=wifiRssi"
               "&key=" + API_KEY;
  if (!http.begin(client, url)) return;
  http.addHeader("Content-Type", "application/json");

  String payload = "{"
    "\"fields\":{"
      "\"deviceId\":{\"stringValue\":\"" + String(deviceId) + "\"},"
      "\"spaceId\":{\"stringValue\":\"" + spaceId + "\"},"
      "\"status\":{\"stringValue\":\"" + String(deviceStatus) + "\"},"
      "\"sensorType\":{\"stringValue\":\"MAX4466\"},"
      "\"sensorPin\":{\"integerValue\":\"" + String(sensorPin) + "\"},"
      "\"ipAddress\":{\"stringValue\":\"" + WiFi.localIP().toString() + "\"},"
      "\"wifiRssi\":{\"integerValue\":\"" + String(WiFi.RSSI()) + "\"}"
    "}"
  "}";

  int code = http.PATCH(payload);
  if (code == 200) {
    Serial.printf("[Presence] %s (D%d) -> %s (spaceId: '%s')\n",
                  deviceId, sensorPin, deviceStatus, spaceId.length() > 0 ? spaceId.c_str() : "none");
  } else {
    Serial.printf("Presence announce error %d (%s): %s\n", code, deviceId, http.getString().c_str());
  }
  http.end();
}

String queryAssignedSpaceIdFromFirestore(const char* deviceId) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;
  http.setTimeout(3000);

  String url = String("https://firestore.googleapis.com/v1/projects/") + PROJECT_ID +
               "/databases/(default)/documents:runQuery?key=" + API_KEY;
  if (!http.begin(client, url)) return "";
  http.addHeader("Content-Type", "application/json");

  String queryJson = "{"
    "\"structuredQuery\":{"
      "\"from\":[{\"collectionId\":\"studySpaces\"}],"
      "\"where\":{"
        "\"fieldFilter\":{"
          "\"field\":{\"fieldPath\":\"deviceId\"},"
          "\"op\":\"EQUAL\","
          "\"value\":{\"stringValue\":\"" + String(deviceId) + "\"}"
        "}"
      "},"
      "\"limit\":1"
    "}"
  "}";

  int code = http.POST(queryJson);
  String matchedSpaceId = "";
  if (code == 200) {
    String response = http.getString();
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
    Serial.printf("Space lookup error %d (%s): %s\n", code, deviceId, http.getString().c_str());
  }
  http.end();
  return matchedSpaceId;
}

// Mic sampling
void readMicPinToDecibels(
  int adcPin,
  float quietVoltsRef,
  float quietDbRef,
  int &outDcBias,
  float &outVpp,
  float &outDb,
  bool &outIsConnected
) {
  float sumVpp = 0.0f;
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
      sumVpp += ((maxSample - minSample) * 3.3f) / 4095.0f;
      validWindows++;
    }
  }

  outDcBias = (totalCount > 0) ? (int)(totalSum / totalCount) : 0;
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

// Firebase upload calls
String buildFirestoreRoomAndLogJson(
  const char* deviceId,
  const String &spaceId,
  int sensorPin,
  float decibels,
  float vpp,
  const char* status,
  bool isConnected,
  const String &timestamp
) {
  bool isAvailable = isConnected && (decibels < NOISY_MIN_DB);
  String spaceDoc = String("projects/") + PROJECT_ID + "/databases/(default)/documents/studySpaces/" + spaceId;
  String logDoc = String("projects/") + PROJECT_ID + "/databases/(default)/documents/esp32s/" + deviceId + "/logs/log_" + String(logNumber);

  return "{"
    "\"update\":{"
      "\"name\":\"" + spaceDoc + "\","
      "\"fields\":{"
        "\"noiseLevel\":{\"doubleValue\":" + String(decibels, 1) + "},"
        "\"status\":{\"stringValue\":\"" + String(status) + "\"},"
        "\"isAvailable\":{\"booleanValue\":" + String(isAvailable ? "true" : "false") + "},"
        "\"lastUpdated\":{\"timestampValue\":\"" + timestamp + "\"}"
      "}"
    "},"
    "\"updateMask\":{\"fieldPaths\":[\"noiseLevel\",\"status\",\"isAvailable\",\"lastUpdated\"]},"
    "\"currentDocument\":{\"exists\":true}"
  "},"
  "{"
    "\"update\":{"
      "\"name\":\"" + logDoc + "\","
      "\"fields\":{"
        "\"logNumber\":{\"integerValue\":\"" + String(logNumber) + "\"},"
        "\"noiseLevel\":{\"doubleValue\":" + String(decibels, 1) + "},"
        "\"rawVolts\":{\"doubleValue\":" + String(vpp, 4) + "},"
        "\"status\":{\"stringValue\":\"" + String(status) + "\"},"
        "\"sensorPin\":{\"integerValue\":\"" + String(sensorPin) + "\"},"
        "\"connectedNetwork\":{\"stringValue\":\"" + WiFi.SSID() + "\"},"
        "\"wifiRssi\":{\"integerValue\":\"" + String(WiFi.RSSI()) + "\"},"
        "\"uptimeSeconds\":{\"integerValue\":\"" + String(millis() / 1000) + "\"},"
        "\"ipAddress\":{\"stringValue\":\"" + WiFi.localIP().toString() + "\"},"
        "\"timestamp\":{\"timestampValue\":\"" + timestamp + "\"}"
      "}"
    "}"
  "}";
}

int commitBatchToFirestore(const String &writesJson) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;
  http.setTimeout(3000);

  String url = String("https://firestore.googleapis.com/v1/projects/") + PROJECT_ID +
               "/databases/(default)/documents:commit?key=" + API_KEY;
  if (!http.begin(client, url)) return -1;
  http.addHeader("Content-Type", "application/json");
  int code = http.POST("{\"writes\":[" + writesJson + "]}");
  http.end();
  return code;
}

// WiFi setup
void connectToWifi() {
  if (WiFi.status() == WL_CONNECTED) return;
  Serial.print("Connecting to WiFi");
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  while (WiFi.status() != WL_CONNECTED) {
    delay(400);
    Serial.print(".");
  }
  Serial.println("\nConnected: " + WiFi.localIP().toString());
}

// Setup
void setup() {
  Serial.begin(115200);
  analogReadResolution(12);
  pinMode(MIC_1_PIN, INPUT);
  analogSetPinAttenuation(MIC_1_PIN, ADC_11db);
  pinMode(MIC_2_PIN, INPUT);
  analogSetPinAttenuation(MIC_2_PIN, ADC_11db);

  WiFi.mode(WIFI_STA);
  connectToWifi();
  configTime(0, 0, "pool.ntp.org", "time.google.com");
  while (time(nullptr) < 100000) delay(200);

  logNumber = (long)time(nullptr);
  lastUploadMillis = millis();
  sendDevicePresenceToFirestore(DEVICE_1_ID, "", "UNASSIGNED", MIC_1_PIN);
  sendDevicePresenceToFirestore(DEVICE_2_ID, "", "UNASSIGNED", MIC_2_PIN);
}

// Main loop
void loop() {
  connectToWifi();
  unsigned long currentMillis = millis();

  // Pairing check
  if ((assignedSpaceId1.length() == 0 || assignedSpaceId2.length() == 0) &&
      (currentMillis - lastPairCheckMillis >= PAIR_CHECK_INTERVAL_MS)) {
    lastPairCheckMillis = currentMillis;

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
  }

  if (assignedSpaceId1.length() == 0 && assignedSpaceId2.length() == 0) {
    return;
  }

  if (currentMillis - lastUploadMillis < UPLOAD_INTERVAL_MS) {
    return;
  }
  lastUploadMillis = currentMillis;

  logNumber++;
  String timestamp = getUtcTimestampString();
  String writesJson = "";

  // Mic 1 code
  if (assignedSpaceId1.length() > 0) {
    int mic1Bias = 0;
    float mic1Vpp = 0.0f, mic1Db = 0.0f;
    bool mic1Connected = false;
    readMicPinToDecibels(MIC_1_PIN, V_REF_MIC_1, DB_OFFSET_1, mic1Bias, mic1Vpp, mic1Db, mic1Connected);
    const char* mic1Status = mic1Connected ? getNoiseStatusFromDb(mic1Db) : "DISCONNECTED";
    Serial.printf("[#%ld] %s (D%d -> %s): %.1f dB (%s)\n", logNumber, DEVICE_1_ID, MIC_1_PIN, assignedSpaceId1.c_str(), mic1Db, mic1Status);
    writesJson += buildFirestoreRoomAndLogJson(DEVICE_1_ID, assignedSpaceId1, MIC_1_PIN, mic1Db, mic1Vpp, mic1Status, mic1Connected, timestamp);
  }

  // Mic 2 code
  if (assignedSpaceId2.length() > 0) {
    int mic2Bias = 0;
    float mic2Vpp = 0.0f, mic2Db = 0.0f;
    bool mic2Connected = false;
    readMicPinToDecibels(MIC_2_PIN, V_REF_MIC_2, DB_OFFSET_2, mic2Bias, mic2Vpp, mic2Db, mic2Connected);
    const char* mic2Status = mic2Connected ? getNoiseStatusFromDb(mic2Db) : "DISCONNECTED";
    Serial.printf("[#%ld] %s (D%d -> %s): %.1f dB (%s)\n", logNumber, DEVICE_2_ID, MIC_2_PIN, assignedSpaceId2.c_str(), mic2Db, mic2Status);
    if (writesJson.length() > 0) writesJson += ",";
    writesJson += buildFirestoreRoomAndLogJson(DEVICE_2_ID, assignedSpaceId2, MIC_2_PIN, mic2Db, mic2Vpp, mic2Status, mic2Connected, timestamp);
  }

  // Firebase commit
  int code = commitBatchToFirestore(writesJson);
  if (code == 404 || code == 400) {
    if (assignedSpaceId1.length() > 0 && queryAssignedSpaceIdFromFirestore(DEVICE_1_ID).length() == 0) {
      assignedSpaceId1 = "";
      sendDevicePresenceToFirestore(DEVICE_1_ID, "", "UNASSIGNED", MIC_1_PIN);
    }
    if (assignedSpaceId2.length() > 0 && queryAssignedSpaceIdFromFirestore(DEVICE_2_ID).length() == 0) {
      assignedSpaceId2 = "";
      sendDevicePresenceToFirestore(DEVICE_2_ID, "", "UNASSIGNED", MIC_2_PIN);
    }
  } else if (code != 200) {
    Serial.printf("Firestore commit error %d\n", code);
  }
}
