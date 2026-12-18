package com.example.silentspot.utils

/**
 * Centralizes application-wide constants for Firestore collections, document field names,
 * noise classification thresholds, user roles, and session storage.
 *
 * Keeping collection and field keys here prevents typos and ensures every repository,
 * activity, and service references the exact same Firestore schema.
 */
object Constants {

    // =========================================================================
    // Firestore Collections & Subcollections
    // =========================================================================
    const val COLLECTION_USERS = "users"
    const val COLLECTION_STUDY_SPACES = "studySpaces"
    const val COLLECTION_ESP32_DEVICES = "esp32s"
    const val SUBCOLLECTION_LOGS = "logs"

    // =========================================================================
    // Firestore User Document Fields
    // =========================================================================
    const val FIELD_EMAIL = "email"
    const val FIELD_PASSWORD = "password"

    // =========================================================================
    // Firestore StudySpace Document Fields
    // =========================================================================
    const val FIELD_NAME = "name"
    const val FIELD_LOCATION = "location"
    const val FIELD_DEVICE_ID = "deviceId"
    const val FIELD_NOISE_LEVEL = "noiseLevel"
    const val FIELD_THRESHOLD = "threshold"
    const val FIELD_STATUS = "status"
    const val FIELD_IS_AVAILABLE = "isAvailable"
    const val FIELD_LAST_UPDATED = "lastUpdated"

    // =========================================================================
    // Firestore Hardware Log Document Fields
    // =========================================================================
    const val FIELD_LOG_NUMBER = "logNumber"
    const val FIELD_RAW_VOLTS = "rawVolts"
    const val FIELD_UPTIME_SECONDS = "uptimeSeconds"
    const val FIELD_CONNECTED_NETWORK = "connectedNetwork"
    const val FIELD_WIFI_RSSI = "wifiRssi"
    const val FIELD_IP_ADDRESS = "ipAddress"

    // Optional Dual-MAX4466 Microphone Diagnostic Fields
    const val FIELD_MIC1_DB = "mic1Db"
    const val FIELD_MIC1_VOLTS = "mic1Volts"
    const val FIELD_MIC1_STATUS = "mic1Status"
    const val FIELD_MIC2_DB = "mic2Db"
    const val FIELD_MIC2_VOLTS = "mic2Volts"
    const val FIELD_MIC2_STATUS = "mic2Status"
    const val FIELD_COMBINE_METHOD = "combineMethod"

    // =========================================================================
    // Noise Classification Thresholds & Defaults (dB)
    // =========================================================================
    const val QUIET_MAX_DB = 60.0
    const val MODERATE_MAX_DB = 69.9
    const val NOISY_MIN_DB = 70.0
    const val DEFAULT_THRESHOLD_DB = 60
    const val DEFAULT_INITIAL_NOISE_DB = 30.0

    const val STATUS_QUIET = "QUIET"
    const val STATUS_MODERATE = "MODERATE"
    const val STATUS_NOISY = "NOISY"

    // =========================================================================
    // Query Limits & Network Settings
    // =========================================================================
    const val DEFAULT_HISTORY_LIMIT = 30L
    const val DEFAULT_LOG_LIMIT = 8L
    const val NETWORK_TIMEOUT_MS = 12_000L
    const val MIN_PASSWORD_LENGTH = 6

    // =========================================================================
    // User Roles & Session Persistence
    // =========================================================================
    const val ROLE_STUDENT = "student"
    const val ROLE_ADMIN = "admin"
    const val PREFS_SESSION_NAME = "silentspot_user_session"

    // =========================================================================
    // Intent Extras, Timers & Hardware Defaults
    // =========================================================================
    const val EXTRA_STUDY_SPACE = "extra_study_space"
    const val SPLASH_DELAY_MS = 1500L
    const val DEFAULT_DEVICE_ID = "esp32_sensor_01"
}
