package com.example.silentspot.utils

object AppConstants {

    // Collections
    const val COLLECTION_USERS = "users"
    const val COLLECTION_STUDY_SPACES = "studySpaces"
    const val COLLECTION_ESP32_DEVICES = "esp32s"
    const val SUBCOLLECTION_LOGS = "logs"

    // Fields
    const val FIELD_EMAIL = "email"
    const val FIELD_PASSWORD = "password"
    const val FIELD_APPROVAL_STATUS = "approvalStatus"

    const val FIELD_NAME = "name"
    const val FIELD_LOCATION = "location"
    const val FIELD_DEVICE_ID = "deviceId"
    const val FIELD_NOISE_LEVEL = "noiseLevel"
    const val FIELD_THRESHOLD = "threshold"
    const val FIELD_STATUS = "status"
    const val FIELD_IS_AVAILABLE = "isAvailable"
    const val FIELD_LAST_UPDATED = "lastUpdated"

    const val FIELD_LOG_NUMBER = "logNumber"
    const val FIELD_RAW_VOLTS = "rawVolts"
    const val FIELD_SENSOR_PIN = "sensorPin"
    const val FIELD_UPTIME_SECONDS = "uptimeSeconds"
    const val FIELD_CONNECTED_NETWORK = "connectedNetwork"
    const val FIELD_WIFI_RSSI = "wifiRssi"
    const val FIELD_IP_ADDRESS = "ipAddress"

    // Thresholds
    const val QUIET_MAX_DB = 60.0
    const val MODERATE_MAX_DB = 69.9
    const val NOISY_MIN_DB = 70.0
    const val DEFAULT_THRESHOLD_DB = 60
    const val DEFAULT_INITIAL_NOISE_DB = 30.0

    const val STATUS_QUIET = "QUIET"
    const val STATUS_MODERATE = "MODERATE"
    const val STATUS_NOISY = "NOISY"

    // Defaults
    const val DEFAULT_HISTORY_LIMIT = 30L
    const val DEFAULT_LOG_LIMIT = 8L
    const val NETWORK_TIMEOUT_MS = 12_000L
    const val MIN_PASSWORD_LENGTH = 6

    const val ROLE_STUDENT = "student"
    const val ROLE_ADMIN = "admin"
    const val APPROVAL_PENDING = "PENDING"
    const val APPROVAL_APPROVED = "APPROVED"
    const val APPROVAL_REJECTED = "REJECTED"
    const val DEFAULT_ADMIN_DOC_ID = "admin_default"
    const val DEFAULT_ADMIN_EMAIL = "admin@silentspot.edu"
    const val DEFAULT_ADMIN_PASSWORD = "Password123"
    const val PREFS_SESSION_NAME = "silentspot_user_session"

    const val EXTRA_STUDY_SPACE = "extra_study_space"
    const val SPLASH_DELAY_MS = 1500L
    const val DEFAULT_DEVICE_ID = "esp32_sensor_01"
}
