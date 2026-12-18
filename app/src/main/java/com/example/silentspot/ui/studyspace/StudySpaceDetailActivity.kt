package com.example.silentspot.ui.studyspace

import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.silentspot.R
import com.example.silentspot.data.model.DeviceLog
import com.example.silentspot.data.model.StudySpace
import com.example.silentspot.data.repository.StudySpaceRepository
import com.example.silentspot.databinding.ActivityStudySpaceDetailBinding
import com.example.silentspot.utils.Constants
import com.example.silentspot.utils.NoiseLevelUtils
import com.example.silentspot.utils.NoiseLevelUtils.applyStatus
import com.example.silentspot.utils.SessionManager
import com.example.silentspot.utils.toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.firestore.ListenerRegistration
import java.util.Locale

/**
 * Administrator-only detail view for a study space and its mapped ESP32 sensor node.
 *
 * Execution Flow:
 * 1. Enforces strict Admin access gate using `SessionManager`.
 * 2. Extracts the selected `StudySpace` Parcelable from Intent extras and binds header/metadata views.
 * 3. Subscribes to `StudySpaceRepository.listenToDeviceLogs()` to show dual-MAX4466 diagnostics + terminal logs.
 * 4. Subscribes to `StudySpaceRepository.listenToNoiseHistory()` to keep the live dB meter and graph updating.
 */
class StudySpaceDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStudySpaceDetailBinding
    private var logsListener: ListenerRegistration? = null
    private var historyListener: ListenerRegistration? = null
    private var currentSpace: StudySpace? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Admin-only access gate
        val currentUser = SessionManager(this).getUser()
        if (currentUser == null || !currentUser.isAdmin) {
            toast("Access denied: Space details and hardware logs are restricted to Administrators.")
            finish()
            return
        }

        binding = ActivityStudySpaceDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbarDetail)
        binding.toolbarDetail.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        val space = readSpaceFromIntent()
        if (space == null) {
            toast("Study space details are unavailable.")
            finish()
            return
        }

        currentSpace = space
        bindSpaceDetails(space)

        val deviceId = space.resolvedDeviceId()
        startListeningToDeviceLogs(deviceId)
        startListeningToNoiseHistory(deviceId, space)
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_space_detail, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return if (item.itemId == R.id.action_delete_space) {
            confirmDeleteSpace()
            true
        } else {
            super.onOptionsItemSelected(item)
        }
    }

    @Suppress("DEPRECATION")
    private fun readSpaceFromIntent(): StudySpace? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Constants.EXTRA_STUDY_SPACE, StudySpace::class.java)
        } else {
            intent.getParcelableExtra(Constants.EXTRA_STUDY_SPACE)
        }

    /**
     * PURPOSE: Populates all header, progress bar, and space metadata fields on screen.
     * INPUT: `space` (`StudySpace`) to display.
     * PROCESS: Formats decibels, updates status pill and progress bar indicator color, and displays device ID, timestamp, and availability.
     * OUTPUT: Updates UI views in `activity_study_space_detail.xml`.
     * CALLS: NoiseLevelUtils helpers and StudySpace.resolvedDeviceId().
     */
    private fun bindSpaceDetails(space: StudySpace) = with(binding) {
        val deviceId = space.resolvedDeviceId()

        tvDetailSpaceName.text = space.name
        tvDetailLocation.text = space.location.ifEmpty { "Campus Area" }
        tvDetailDb.text = NoiseLevelUtils.formatDb(space.noiseLevel)

        val status = tvDetailStatus.applyStatus(space.noiseLevel)
        progressNoiseLevel.progress = NoiseLevelUtils.progress(space.noiseLevel, space.threshold)
        progressNoiseLevel.setIndicatorColor(resolveColor(NoiseLevelUtils.statusColor(status)))

        tvDetailThresholdLabel.text = getString(R.string.label_threshold, space.threshold)
        tvDetailDeviceId.text = deviceId
        tvDetailLastUpdated.text = NoiseLevelUtils.formatTimestamp(space.lastUpdated)

        tvDetailAvailability.setText(if (space.isAvailable) R.string.label_available else R.string.label_unavailable)
        tvDetailAvailability.setTextColor(
            resolveColor(if (space.isAvailable) R.color.colorQuiet else R.color.colorNoisy)
        )

        tvDeviceAreaInfo.text = "Device ID: $deviceId | Area: ${space.name}"
    }

    /**
     * PURPOSE: Streams hardware telemetry logs for this room's ESP32 and updates diagnostics.
     * INPUT: `deviceId` identifying the ESP32 node.
     * PROCESS: Subscribes to `StudySpaceRepository.listenToDeviceLogs()`, passes the newest log to `updateDualMicrophoneDiagnostics()`, and renders console lines.
     * OUTPUT: Keeps dual-microphone diagnostics and terminal log console live.
     * CALLS: StudySpaceRepository.listenToDeviceLogs(), updateDualMicrophoneDiagnostics(), and DeviceLog.toConsoleLine().
     */
    private fun startListeningToDeviceLogs(deviceId: String) {
        logsListener = StudySpaceRepository.listenToDeviceLogs(
            deviceId = deviceId,
            onUpdate = { deviceLogs ->
                if (isFinishing || isDestroyed) return@listenToDeviceLogs
                updateDualMicrophoneDiagnostics(deviceLogs.firstOrNull())
                binding.tvDeviceLogsConsole.text = if (deviceLogs.isEmpty()) {
                    "Waiting for incoming logs from $deviceId..."
                } else {
                    deviceLogs.joinToString("\n") { it.toConsoleLine() }
                }
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@listenToDeviceLogs
                updateDualMicrophoneDiagnostics(null)
                binding.tvDeviceLogsConsole.text = "Error reading logs: $errorMessage"
            }
        )
    }

    /**
     * PURPOSE: Updates the Dual MAX4466 Microphone diagnostic card from the latest ESP32 log.
     * INPUT: Nullable `latestLog` (`DeviceLog`).
     * PROCESS: Displays independent dB, Vpp, and OK/DISCONNECTED status for Mic 1 and Mic 2 when dual-mic data is present, or handles legacy single-mic / offline states clearly.
     * OUTPUT: Updates the dual-mic diagnostic labels and status colors.
     * CALLS: ContextCompat.getColor() and NoiseLevelUtils.statusColor().
     */
    private fun updateDualMicrophoneDiagnostics(latestLog: DeviceLog?) = with(binding) {
        if (latestLog == null) {
            tvDualMicCombineMode.text = "Waiting for telemetry"
            tvDualMicCombineMode.setTextColor(resolveColor(R.color.colorTextMuted))
            resetMicCard(tvMic1Reading, tvMic1Voltage, tvMic1Status)
            resetMicCard(tvMic2Reading, tvMic2Voltage, tvMic2Status)
            return@with
        }

        if (!latestLog.hasDualMicData) {
            tvDualMicCombineMode.text = "Single-Mic Legacy Mode"
            tvDualMicCombineMode.setTextColor(resolveColor(R.color.colorModerate))
            tvMic1Reading.text = latestLog.noiseLevel?.let { String.format(Locale.US, "%.1f dB", it) } ?: "-- dB"
            tvMic1Voltage.text = latestLog.rawVolts?.let { String.format(Locale.US, "Vpp: %.4f V", it) } ?: "Vpp: -- V"
            tvMic1Status.text = "Status: ACTIVE"
            tvMic1Status.setTextColor(resolveColor(R.color.colorQuiet))

            tvMic2Reading.text = "-- dB"
            tvMic2Voltage.text = "Not reported"
            tvMic2Status.text = "Status: N/A"
            tvMic2Status.setTextColor(resolveColor(R.color.colorTextMuted))
            return@with
        }

        tvDualMicCombineMode.text = formatCombineMethodLabel(latestLog.combineMethod)
        tvDualMicCombineMode.setTextColor(
            resolveColor(
                if (latestLog.combineMethod == "ENERGY_AVG") R.color.colorQuiet else R.color.colorModerate
            )
        )

        bindSingleMicCard(
            readingView = tvMic1Reading,
            voltageView = tvMic1Voltage,
            statusView = tvMic1Status,
            decibels = latestLog.mic1Db,
            volts = latestLog.mic1Volts,
            micStatus = latestLog.mic1Status
        )
        bindSingleMicCard(
            readingView = tvMic2Reading,
            voltageView = tvMic2Voltage,
            statusView = tvMic2Status,
            decibels = latestLog.mic2Db,
            volts = latestLog.mic2Volts,
            micStatus = latestLog.mic2Status
        )
    }

    private fun bindSingleMicCard(
        readingView: android.widget.TextView,
        voltageView: android.widget.TextView,
        statusView: android.widget.TextView,
        decibels: Double?,
        volts: Double?,
        micStatus: String?
    ) {
        val statusText = micStatus ?: "UNKNOWN"
        val isDisconnected = statusText.equals("DISCONNECTED", ignoreCase = true)

        readingView.text = if (isDisconnected || decibels == null) {
            "-- dB"
        } else {
            String.format(Locale.US, "%.1f dB", decibels)
        }
        voltageView.text = volts?.let { String.format(Locale.US, "Vpp: %.4f V", it) } ?: "Vpp: -- V"
        statusView.text = "Status: $statusText"
        statusView.setTextColor(
            resolveColor(if (isDisconnected || statusText == "UNKNOWN") R.color.colorNoisy else R.color.colorQuiet)
        )
    }

    private fun resetMicCard(
        readingView: android.widget.TextView,
        voltageView: android.widget.TextView,
        statusView: android.widget.TextView
    ) {
        readingView.text = "-- dB"
        voltageView.text = "Vpp: -- V"
        statusView.text = "Status: --"
        statusView.setTextColor(resolveColor(R.color.colorTextMuted))
    }

    private fun formatCombineMethodLabel(combineMethod: String?): String = when (combineMethod) {
        "ENERGY_AVG" -> "Combined: Acoustic Energy Avg"
        "MIC1_ONLY" -> "Fallback: Mic 1 Only"
        "MIC2_ONLY" -> "Fallback: Mic 2 Only"
        "NONE" -> "Sensors Disconnected"
        else -> combineMethod ?: "Dual-Mic Active"
    }

    private fun startListeningToNoiseHistory(deviceId: String, space: StudySpace) {
        historyListener = StudySpaceRepository.listenToNoiseHistory(
            deviceId = deviceId,
            onUpdate = { readings ->
                if (isFinishing || isDestroyed) return@listenToNoiseHistory
                binding.noiseGraph.setData(readings, space.threshold)
                readings.lastOrNull()?.let { latestDb ->
                    bindSpaceDetails(space.copy(noiseLevel = latestDb.toDouble()))
                }
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@listenToNoiseHistory
                binding.tvGraphCaption.text = "Error reading history: $errorMessage"
            }
        )
    }

    private fun confirmDeleteSpace() {
        val targetSpace = currentSpace ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete Study Space?")
            .setMessage("Are you sure you want to permanently delete '${targetSpace.name}' (${targetSpace.location}) and its sensor mappings?")
            .setPositiveButton("Delete") { _, _ ->
                StudySpaceRepository.deleteStudySpace(
                    spaceId = targetSpace.id,
                    onSuccess = {
                        if (isFinishing || isDestroyed) return@deleteStudySpace
                        toast("Deleted study space '${targetSpace.name}'")
                        finish()
                    },
                    onError = { errorMessage ->
                        if (isFinishing || isDestroyed) return@deleteStudySpace
                        toast("Failed to delete space: $errorMessage")
                    }
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun resolveColor(colorResId: Int): Int = ContextCompat.getColor(this, colorResId)

    override fun onDestroy() {
        logsListener?.remove()
        historyListener?.remove()
        super.onDestroy()
    }
}
