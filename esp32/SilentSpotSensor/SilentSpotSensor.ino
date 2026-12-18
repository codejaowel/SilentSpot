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

const char* DEVICE_ID     = "esp32_sensor_01";

const int           MIC_1_PIN              = 35;
const int           MIC_2_PIN              = 34;
const unsigned long UPLOAD_INTERVAL_MS     = 1000;
const unsigned long PAIR_CHECK_INTERVAL_MS = 3000;
const int           SUB_WINDOWS            = 5;
const int           SUB_WINDOW_MS          = 40;

// Calibration & thresholds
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

String assignedSpaceId = "";
unsigned long lastUploadMillis = 0;
unsigned long lastPairCheckMillis = 0;
long logNumber = 0;

// Noise classification & dB math
String isoNow() {
  time_t now;
  time(&now);
  struct tm timeInfo;
  gmtime_r(&now, &timeInfo);
  char buffer[25];
  strftime(buffer, sizeof(buffer), "%Y-%m-%dT%H:%M:%SZ", &timeInfo);
  return String(buffer);
}

const char* classifyNoise(float decibels) {
  if (decibels >= NOISY_MIN_DB) return "NOISY";
  if (decibels > QUIET_MAX_DB) return "MODERATE";
  return "QUIET";
}

// Firebase pairing calls
void announceDevicePresence(const String &spaceId, const char* deviceStatus) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;
  http.setTimeout(3000);

  String url = String("https://firestore.googleapis.com/v1/projects/") + PROJECT_ID +
               "/databases/(default)/documents/esp32s/" + DEVICE_ID +
               "?updateMask.fieldPaths=deviceId"
               "&updateMask.fieldPaths=spaceId"
               "&updateMask.fieldPaths=status"
               "&updateMask.fieldPaths=sensorType"
               "&updateMask.fieldPaths=ipAddress"
               "&updateMask.fieldPaths=wifiRssi"
               "&key=" + API_KEY;
  if (!http.begin(client, url)) return;
  http.addHeader("Content-Type", "application/json");

  String payload = "{"
    "\"fields\":{"
      "\"deviceId\":{\"stringValue\":\"" + String(DEVICE_ID) + "\"},"
      "\"spaceId\":{\"stringValue\":\"" + spaceId + "\"},"
      "\"status\":{\"stringValue\":\"" + String(deviceStatus) + "\"},"
      "\"sensorType\":{\"stringValue\":\"DUAL_MAX4466\"},"
      "\"ipAddress\":{\"stringValue\":\"" + WiFi.localIP().toString() + "\"},"
      "\"wifiRssi\":{\"integerValue\":\"" + String(WiFi.RSSI()) + "\"}"
    "}"
  "}";

  int code = http.PATCH(payload);
  if (code == 200) {
    Serial.printf("[Presence] %s -> %s (spaceId: '%s')\n",
                  DEVICE_ID, deviceStatus, spaceId.length() > 0 ? spaceId.c_str() : "none");
  } else {
    Serial.printf("Presence announce error %d: %s\n", code, http.getString().c_str());
  }
  http.end();
}

String findAssignedStudySpaceId() {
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
          "\"value\":{\"stringValue\":\"" + String(DEVICE_ID) + "\"}"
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
    Serial.printf("Space lookup error %d: %s\n", code, http.getString().c_str());
  }
  http.end();
  return matchedSpaceId;
}

// Mic sampling & dual-mic combine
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

// Firebase telemetry upload
bool uploadDualMicTelemetry(
  const String &spaceId,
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
  if (!http.begin(client, url)) return true;
  http.addHeader("Content-Type", "application/json");

  String spaceDoc = String("projects/") + PROJECT_ID + "/databases/(default)/documents/studySpaces/" + spaceId;
  String logDoc = String("projects/") + PROJECT_ID + "/databases/(default)/documents/esp32s/" + DEVICE_ID + "/logs/log_" + String(logNumber);

  String payload = "{"
    "\"writes\":["
      "{"
        "\"update\":{"
          "\"name\":\"" + spaceDoc + "\","
          "\"fields\":{"
            "\"noiseLevel\":{\"doubleValue\":" + String(combinedDb, 1) + "},"
            "\"status\":{\"stringValue\":\"" + String(overallStatus) + "\"},"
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
  bool stillPaired = true;

  if (code == 200) {
    Serial.printf("[Sync #%ld] Room: %s | Combined: %.1f dB (%s | %s) | M1: %.1f dB (%s) | M2: %.1f dB (%s)\n",
                  logNumber, spaceId.c_str(), combinedDb, overallStatus, combineMethod, mic1Db, mic1Status, mic2Db, mic2Status);
  } else if (code == 404 || code == 400) {
    Serial.printf("[Unpaired] Study space '%s' no longer exists (HTTP %d). Waiting for Admin...\n",
                  spaceId.c_str(), code);
    stillPaired = false;
  } else {
    Serial.printf("Firestore commit error %d: %s\n", code, http.getString().c_str());
  }
  http.end();
  return stillPaired;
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
  announceDevicePresence("", "UNASSIGNED");
}

void loop() {
  connectWiFi();

  unsigned long currentMillis = millis();

  // Pairing check
  if (assignedSpaceId.length() == 0) {
    if (currentMillis - lastPairCheckMillis >= PAIR_CHECK_INTERVAL_MS) {
      lastPairCheckMillis = currentMillis;
      String foundSpaceId = findAssignedStudySpaceId();
      if (foundSpaceId.length() > 0) {
        assignedSpaceId = foundSpaceId;
        Serial.printf("[Paired] Assigned by Admin to studySpaces/%s\n", assignedSpaceId.c_str());
        announceDevicePresence(assignedSpaceId, "PAIRED");
      } else {
        Serial.printf("Waiting for Admin to add device '%s' in SilentSpot app...\n", DEVICE_ID);
      }
    }
    return;
  }

  if (currentMillis - lastUploadMillis < UPLOAD_INTERVAL_MS) {
    return;
  }
  lastUploadMillis = currentMillis;

  // Mic 1
  int mic1Min = 0, mic1Max = 0, mic1Bias = 0;
  float mic1Vpp = 0.0f, mic1Db = 0.0f;
  bool mic1Connected = false;
  sampleMicrophone(MIC_1_PIN, V_REF_MIC_1, DB_OFFSET_1, mic1Min, mic1Max, mic1Bias, mic1Vpp, mic1Db, mic1Connected);
  const char* mic1Status = mic1Connected ? classifyNoise(mic1Db) : "DISCONNECTED";

  // Mic 2
  int mic2Min = 0, mic2Max = 0, mic2Bias = 0;
  float mic2Vpp = 0.0f, mic2Db = 0.0f;
  bool mic2Connected = false;
  sampleMicrophone(MIC_2_PIN, V_REF_MIC_2, DB_OFFSET_2, mic2Min, mic2Max, mic2Bias, mic2Vpp, mic2Db, mic2Connected);
  const char* mic2Status = mic2Connected ? classifyNoise(mic2Db) : "DISCONNECTED";

  // Combine & upload
  const char* combineMethod = "NONE";
  float combinedDb = combineMicrophones(mic1Db, mic1Connected, mic2Db, mic2Connected, combineMethod);
  bool anyMicConnected = mic1Connected || mic2Connected;
  const char* overallStatus = anyMicConnected ? classifyNoise(combinedDb) : "OFFLINE";
  float combinedVpp = (mic1Vpp > mic2Vpp) ? mic1Vpp : mic2Vpp;

  bool stillPaired = uploadDualMicTelemetry(
    assignedSpaceId,
    combinedDb, combinedVpp, overallStatus,
    mic1Db, mic1Vpp, mic1Status,
    mic2Db, mic2Vpp, mic2Status,
    combineMethod, anyMicConnected
  );

  if (!stillPaired) {
    assignedSpaceId = "";
    lastPairCheckMillis = currentMillis;
    announceDevicePresence("", "UNASSIGNED");
  }
}
