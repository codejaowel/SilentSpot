/*
 * SilentSpot ESP32 Noise Sensor
 * Writes to Firestore (REST API) using the same schema the Android app reads:
 *   studySpaces/{SPACE_ID}          -> noiseLevel, status, threshold, deviceId, lastUpdated, ...
 *   esp32s/{DEVICE_ID}/logs/{logN}  -> logNumber, status, connectedNetwork, wifiRssi, uptimeSeconds, ipAddress, timestamp
 *
 * Hardware: MAX4466 analog sound sensor -> GPIO34
 * Board: ESP32 Dev Module
 */
#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <HTTPClient.h>
#include <time.h>
#include <math.h>

// ---------- CONFIG ----------
const char* WIFI_SSID     = "YOUR_WIFI_SSID";
const char* WIFI_PASSWORD = "YOUR_WIFI_PASSWORD";

const char* PROJECT_ID = "silentspot-e15ee";
const char* API_KEY    = "AIzaSyBddLws6B4ZPE-W7Gea8YQeh792pzjKEi8";

const char* DEVICE_ID  = "esp32_sensor_01";
const char* SPACE_ID   = "library_room_1";     // Firestore doc id in studySpaces
const char* SPACE_NAME = "Library Room 1";
const char* LOCATION   = "2nd Floor, Main Library";
const int   THRESHOLD  = 60;                   // dB

const int   MIC_PIN               = 34;
const unsigned long UPLOAD_INTERVAL_MS = 1000; // reading upload every 1 second
const int   SUB_WINDOWS           = 10;
const int   SUB_WINDOW_MS         = 50;

// ---------- CALIBRATION ----------
const float V_REF_QUIET = 0.030; // 30 mV idle noise floor
const float DB_QUIET    = 35.0;  // 35 dB reference in quiet room
const float DB_MIN      = 30.0;
const float DB_MAX      = 95.0;

const float QUIET_MAX    = 40.0;
const float MODERATE_MAX = 60.0;

unsigned long lastUpload = 0;
long logNumber = 0;

struct SoundReading {
  float db;
  float vpp;
  int minRaw;
  int maxRaw;
  int dcBias;
  bool isConnected;
};

String baseUrl() {
  return String("https://firestore.googleapis.com/v1/projects/") + PROJECT_ID +
         "/databases/(default)/documents/";
}

String isoNow() {
  time_t now; time(&now);
  struct tm t; gmtime_r(&now, &t);
  char buf[25]; strftime(buf, sizeof(buf), "%Y-%m-%dT%H:%M:%SZ", &t);
  return buf;
}

const char* classify(float db) {
  if (db <= QUIET_MAX) return "QUIET";
  if (db <= MODERATE_MAX) return "MODERATE";
  return "NOISY";
}

SoundReading sampleSound() {
  float sumVpp = 0.0f;
  int globalMin = 4095;
  int globalMax = 0;
  long totalSum = 0;
  long totalCount = 0;
  int validWindows = 0;

  for (int w = 0; w < SUB_WINDOWS; w++) {
    unsigned long start = millis();
    int minV = 4095, maxV = 0;

    while (millis() - start < (unsigned long)SUB_WINDOW_MS) {
      int s = analogRead(MIC_PIN);
      if (s > 0 && s < 4095) {
        if (s > maxV) maxV = s;
        if (s < minV) minV = s;
        totalSum += s;
        totalCount++;
      }
    }

    if (maxV >= minV && maxV > 0) {
      float windowVpp = ((maxV - minV) * 3.3f) / 4095.0f;
      sumVpp += windowVpp;
      validWindows++;

      if (minV < globalMin) globalMin = minV;
      if (maxV > globalMax) globalMax = maxV;
    }
  }

  int dcBias = (totalCount > 0) ? (int)(totalSum / totalCount) : 2048;
  float avgVpp = (validWindows > 0) ? (sumVpp / validWindows) : 0.0f;

  bool connected = true;
  if (globalMin == 4095 && globalMax == 0) connected = false;
  else if (dcBias < 350 || dcBias > 3750) connected = false;

  float db = 0.0;
  if (connected) {
    if (avgVpp <= V_REF_QUIET) {
      db = 32.0f + (avgVpp / V_REF_QUIET) * 3.0f;
    } else {
      db = 20.0f * log10(avgVpp / V_REF_QUIET) + DB_QUIET;
    }
    db = constrain(db, DB_MIN, DB_MAX);
  }

  SoundReading r;
  r.db = roundf(db * 10.0f) / 10.0f;
  r.vpp = avgVpp;
  r.minRaw = (globalMin == 4095) ? 0 : globalMin;
  r.maxRaw = globalMax;
  r.dcBias = dcBias;
  r.isConnected = connected;
  return r;
}

bool firestorePatch(const String& path, const String& fieldsJson, const String& mask) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;
  http.setTimeout(2500);
  String url = baseUrl() + path + "?key=" + API_KEY + mask;
  if (!http.begin(client, url)) return false;
  http.addHeader("Content-Type", "application/json");
  int code = http.sendRequest("PATCH", "{\"fields\":" + fieldsJson + "}");
  if (code != 200) Serial.printf("Firestore %s -> %d %s\n", path.c_str(), code, http.getString().c_str());
  http.end();
  return code == 200;
}

void uploadReading(const SoundReading& r) {
  logNumber++;
  String ts = isoNow();
  String dbStr = String(r.db, 1);

  // 1) Update studySpace document
  String fSpace = "{"
    "\"name\":{\"stringValue\":\"" + String(SPACE_NAME) + "\"},"
    "\"location\":{\"stringValue\":\"" + String(LOCATION) + "\"},"
    "\"noiseLevel\":{\"doubleValue\":" + dbStr + "},"
    "\"threshold\":{\"integerValue\":\"" + String(THRESHOLD) + "\"},"
    "\"status\":{\"stringValue\":\"" + classify(r.db) + "\"},"
    "\"deviceId\":{\"stringValue\":\"" + String(DEVICE_ID) + "\"},"
    "\"lastUpdated\":{\"timestampValue\":\"" + ts + "\"}"
  "}";
  String mask = "&updateMask.fieldPaths=name&updateMask.fieldPaths=location"
                "&updateMask.fieldPaths=noiseLevel&updateMask.fieldPaths=threshold"
                "&updateMask.fieldPaths=status&updateMask.fieldPaths=deviceId"
                "&updateMask.fieldPaths=lastUpdated";
  firestorePatch("studySpaces/" + String(SPACE_ID), fSpace, mask);

  // 2) Append log for graph & history
  String fLog = "{"
    "\"logNumber\":{\"integerValue\":\"" + String(logNumber) + "\"},"
    "\"noiseLevel\":{\"doubleValue\":" + dbStr + "},"
    "\"status\":{\"stringValue\":\"ONLINE\"},"
    "\"connectedNetwork\":{\"stringValue\":\"" + WiFi.SSID() + "\"},"
    "\"wifiRssi\":{\"integerValue\":\"" + String(WiFi.RSSI()) + "\"},"
    "\"uptimeSeconds\":{\"integerValue\":\"" + String(millis() / 1000) + "\"},"
    "\"ipAddress\":{\"stringValue\":\"" + WiFi.localIP().toString() + "\"},"
    "\"timestamp\":{\"timestampValue\":\"" + ts + "\"}"
  "}";
  firestorePatch("esp32s/" + String(DEVICE_ID) + "/logs/log_" + String(logNumber), fLog, "");

  Serial.printf("[1s] %5.1f dB (%-8s) | Vpp: %.3fV (raw %4d..%4d) | Log #%ld\n",
                r.db, classify(r.db), r.vpp, r.minRaw, r.maxRaw, logNumber);
}

void connectWiFi() {
  if (WiFi.status() == WL_CONNECTED) return;
  Serial.print("Connecting to WiFi");
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  while (WiFi.status() != WL_CONNECTED) { delay(400); Serial.print("."); }
  Serial.println("\nConnected: " + WiFi.localIP().toString());
}

void setup() {
  Serial.begin(115200);
  analogReadResolution(12);
  analogSetPinAttenuation(MIC_PIN, ADC_11db);

  WiFi.mode(WIFI_STA);
  connectWiFi();
  configTime(0, 0, "pool.ntp.org", "time.google.com");
  while (time(nullptr) < 100000) delay(200);

  logNumber = (long)time(nullptr);
  lastUpload = millis();
}

void loop() {
  connectWiFi();
  SoundReading reading = sampleSound();

  if (millis() - lastUpload >= UPLOAD_INTERVAL_MS) {
    lastUpload = millis();
    uploadReading(reading);
  }
}
