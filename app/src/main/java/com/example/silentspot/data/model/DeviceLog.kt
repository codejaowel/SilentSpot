package com.example.silentspot.data.model

import java.util.Locale

/**
 * Represents a single hardware telemetry entry from `esp32s/{deviceId}/logs/{logId}`.
 *
 * Dual-microphone fields (`mic1*`, `mic2*`, `combineMethod`) are optional so older
 * single-microphone log documents continue to load cleanly without errors.
 */
data class DeviceLog(
    val documentId: String = "",
    val logNumber: Long = 0L,
    val status: String = "ONLINE",
    val noiseLevel: Double? = null,
    val rawVolts: Double? = null,
    val connectedNetwork: String = "WiFi",
    val wifiRssi: Long = 0L,
    val uptimeSeconds: Long = 0L,
    val ipAddress: String = "0.0.0.0",
    val mic1Db: Double? = null,
    val mic1Volts: Double? = null,
    val mic1Status: String? = null,
    val mic2Db: Double? = null,
    val mic2Volts: Double? = null,
    val mic2Status: String? = null,
    val combineMethod: String? = null
) {

    /** True when the log entry includes independent readings from the dual MAX4466 sensors. */
    val hasDualMicData: Boolean
        get() = mic1Db != null || mic2Db != null || mic1Status != null || mic2Status != null

    /**
     * PURPOSE: Formats this log entry as a single human-readable console line for admins.
     * INPUT: Uses all telemetry and optional dual-mic fields on this DeviceLog.
     * PROCESS: Builds the base telemetry string (ID, status, dB, network, RSSI, uptime, IP) and appends Mic 1 and Mic 2 readings if available.
     * OUTPUT: Formatted single-line string for the live diagnostics console.
     * CALLS: String.format with Locale.US for consistent decimal output.
     */
    fun toConsoleLine(): String {
        val dbText = noiseLevel?.let { String.format(Locale.US, " | %.1f dB", it) }.orEmpty()
        val dualMicText = if (hasDualMicData) {
            val m1 = formatMicPart("M1", mic1Db, mic1Status)
            val m2 = formatMicPart("M2", mic2Db, mic2Status)
            " | $m1 | $m2"
        } else {
            ""
        }
        return "[$documentId] $status$dbText$dualMicText | $connectedNetwork (${wifiRssi}dBm) | Uptime: ${uptimeSeconds}s | IP: $ipAddress"
    }

    private fun formatMicPart(label: String, decibels: Double?, micStatus: String?): String {
        val dbValue = decibels?.let { String.format(Locale.US, "%.1fdB", it) } ?: "--"
        val statusValue = micStatus ?: "UNKNOWN"
        return "$label:$dbValue($statusValue)"
    }
}
