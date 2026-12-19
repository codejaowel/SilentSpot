package com.example.silentspot.data.model

import java.util.Locale

data class DeviceLog(
    val documentId: String = "",
    val logNumber: Long = 0L,
    val status: String = "ONLINE",
    val noiseLevel: Double? = null,
    val rawVolts: Double? = null,
    val sensorPin: Long? = null,
    val connectedNetwork: String = "WiFi",
    val wifiRssi: Long = 0L,
    val uptimeSeconds: Long = 0L,
    val ipAddress: String = "0.0.0.0"
) {

    fun formatLogLineForConsole(): String {
        val dbText = noiseLevel?.let { String.format(Locale.US, " | %.1f dB", it) }.orEmpty()
        val pinText = sensorPin?.let { " | GPIO $it" }.orEmpty()
        val voltsText = rawVolts?.let { String.format(Locale.US, " | Vpp: %.3fV", it) }.orEmpty()
        return "[$documentId] $status$dbText$pinText$voltsText | $connectedNetwork (${wifiRssi}dBm) | Uptime: ${uptimeSeconds}s | IP: $ipAddress"
    }
}
