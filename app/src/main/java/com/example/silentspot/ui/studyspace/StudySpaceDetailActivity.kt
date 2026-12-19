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
import com.example.silentspot.utils.AppConstants
import com.example.silentspot.utils.NoiseLevelUtils
import com.example.silentspot.utils.NoiseLevelUtils.applyNoiseStatusToBadge
import com.example.silentspot.utils.SessionManager
import com.example.silentspot.utils.showShortToast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.firestore.ListenerRegistration
import java.util.Locale

class StudySpaceDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStudySpaceDetailBinding
    private var logsListener: ListenerRegistration? = null
    private var historyListener: ListenerRegistration? = null
    private var currentSpace: StudySpace? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Admin gate
        val currentUser = SessionManager(this).getUserFromPrefs()
        if (currentUser == null || !currentUser.isAdmin) {
            showShortToast("Access denied: Space details and hardware logs are restricted to Administrators.")
            finish()
            return
        }

        binding = ActivityStudySpaceDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbarDetail)
        binding.toolbarDetail.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        val space = getStudySpaceFromIntent()
        if (space == null) {
            showShortToast("Study space details are unavailable.")
            finish()
            return
        }

        currentSpace = space
        renderSpaceDetailsHeader(space)

        val deviceId = space.getAssignedDeviceIdOrDefault()
        subscribeToHardwareLogs(deviceId)
        subscribeToDetailNoiseGraph(deviceId, space)
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_space_detail, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return if (item.itemId == R.id.action_delete_space) {
            confirmAndDeleteSpaceFromDetail()
            true
        } else {
            super.onOptionsItemSelected(item)
        }
    }

    // Space details
    @Suppress("DEPRECATION")
    private fun getStudySpaceFromIntent(): StudySpace? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(AppConstants.EXTRA_STUDY_SPACE, StudySpace::class.java)
        } else {
            intent.getParcelableExtra(AppConstants.EXTRA_STUDY_SPACE)
        }

    private fun renderSpaceDetailsHeader(space: StudySpace) = with(binding) {
        val deviceId = space.getAssignedDeviceIdOrDefault()

        tvDetailSpaceName.text = space.name
        tvDetailLocation.text = space.location.ifEmpty { "Campus Area" }
        tvDetailDb.text = NoiseLevelUtils.formatDbToText(space.noiseLevel)

        val status = tvDetailStatus.applyNoiseStatusToBadge(space.noiseLevel)
        progressNoiseLevel.progress = NoiseLevelUtils.calculateNoiseProgressPercent(space.noiseLevel, space.threshold)
        progressNoiseLevel.setIndicatorColor(getThemeColorInt(NoiseLevelUtils.getStatusColorRes(status)))

        tvDetailThresholdLabel.text = getString(R.string.label_threshold, space.threshold)
        tvDetailDeviceId.text = deviceId
        tvDetailLastUpdated.text = NoiseLevelUtils.formatTimestampToReadableTime(space.lastUpdated)

        tvDetailAvailability.setText(if (space.isAvailable) R.string.label_available else R.string.label_unavailable)
        tvDetailAvailability.setTextColor(
            getThemeColorInt(if (space.isAvailable) R.color.colorQuiet else R.color.colorNoisy)
        )

        tvDeviceAreaInfo.text = "Device ID: $deviceId | Area: ${space.name}"
    }

    // Hardware logs & sensor diagnostics
    private fun subscribeToHardwareLogs(deviceId: String) {
        logsListener = StudySpaceRepository.observeDeviceLogsFromFirestore(
            deviceId = deviceId,
            onUpdate = { deviceLogs ->
                if (isFinishing || isDestroyed) return@observeDeviceLogsFromFirestore
                renderSensorDiagnosticsCard(deviceLogs.firstOrNull())
                binding.tvDeviceLogsConsole.text = if (deviceLogs.isEmpty()) {
                    "Waiting for incoming logs from $deviceId..."
                } else {
                    deviceLogs.joinToString("\n") { it.formatLogLineForConsole() }
                }
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@observeDeviceLogsFromFirestore
                renderSensorDiagnosticsCard(null)
                binding.tvDeviceLogsConsole.text = "Error reading logs: $errorMessage"
            }
        )
    }

    private fun renderSensorDiagnosticsCard(latestLog: DeviceLog?) = with(binding) {
        if (latestLog == null) {
            tvSensorPin.text = "GPIO --"
            tvSensorReading.text = "-- dB"
            tvSensorVoltage.text = "Vpp: -- V"
            tvSensorStatus.text = "WAITING"
            tvSensorStatus.setBackgroundResource(R.drawable.bg_bento_subtle)
            tvSensorStatus.setTextColor(getThemeColorInt(R.color.colorTextMuted))
            return@with
        }

        val isDisconnected = latestLog.status.equals("DISCONNECTED", ignoreCase = true)
        tvSensorPin.text = latestLog.sensorPin?.let { "GPIO $it" } ?: "GPIO --"
        tvSensorReading.text = if (isDisconnected || latestLog.noiseLevel == null) {
            "-- dB"
        } else {
            String.format(Locale.US, "%.1f dB", latestLog.noiseLevel)
        }
        tvSensorVoltage.text = latestLog.rawVolts?.let { String.format(Locale.US, "Vpp: %.4f V", it) } ?: "Vpp: -- V"

        if (isDisconnected) {
            tvSensorStatus.text = "DISCONNECTED"
            tvSensorStatus.setBackgroundResource(R.drawable.bg_status_noisy)
            tvSensorStatus.setTextColor(getThemeColorInt(R.color.colorNoisy))
        } else if (latestLog.noiseLevel != null) {
            tvSensorStatus.applyNoiseStatusToBadge(latestLog.noiseLevel)
        } else {
            tvSensorStatus.text = latestLog.status
            tvSensorStatus.setBackgroundResource(R.drawable.bg_status_quiet)
            tvSensorStatus.setTextColor(getThemeColorInt(R.color.colorQuiet))
        }
    }

    // Noise history
    private fun subscribeToDetailNoiseGraph(deviceId: String, space: StudySpace) {
        historyListener = StudySpaceRepository.observeNoiseHistoryFromFirestore(
            deviceId = deviceId,
            onUpdate = { readings ->
                if (isFinishing || isDestroyed) return@observeNoiseHistoryFromFirestore
                binding.noiseGraph.updateWaveformData(readings, space.threshold)
                readings.lastOrNull()?.let { latestDb ->
                    renderSpaceDetailsHeader(space.copy(noiseLevel = latestDb.toDouble()))
                }
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@observeNoiseHistoryFromFirestore
                binding.tvGraphCaption.text = "Error reading history: $errorMessage"
            }
        )
    }

    // Delete space
    private fun confirmAndDeleteSpaceFromDetail() {
        val targetSpace = currentSpace ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete Study Space?")
            .setMessage("Are you sure you want to permanently delete '${targetSpace.name}' (${targetSpace.location}) and its sensor mappings?")
            .setPositiveButton("Delete") { _, _ ->
                StudySpaceRepository.deleteStudySpaceFromFirestore(
                    spaceId = targetSpace.id,
                    onSuccess = {
                        if (isFinishing || isDestroyed) return@deleteStudySpaceFromFirestore
                        showShortToast("Deleted study space '${targetSpace.name}'")
                        finish()
                    },
                    onError = { errorMessage ->
                        if (isFinishing || isDestroyed) return@deleteStudySpaceFromFirestore
                        showShortToast("Failed to delete space: $errorMessage")
                    }
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun getThemeColorInt(colorResId: Int): Int = ContextCompat.getColor(this, colorResId)

    override fun onDestroy() {
        logsListener?.remove()
        historyListener?.remove()
        super.onDestroy()
    }
}
