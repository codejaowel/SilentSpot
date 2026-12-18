package com.example.silentspot.ui.dashboard

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.silentspot.R
import com.example.silentspot.data.model.StudySpace
import com.example.silentspot.data.model.User
import com.example.silentspot.data.repository.AuthRepository
import com.example.silentspot.data.repository.StudySpaceRepository
import com.example.silentspot.databinding.ActivityDashboardBinding
import com.example.silentspot.databinding.DialogAddStudySpaceBinding
import com.example.silentspot.ui.auth.LoginActivity
import com.example.silentspot.ui.studyspace.StudySpaceDetailActivity
import com.example.silentspot.utils.Constants
import com.example.silentspot.utils.NoiseLevelUtils
import com.example.silentspot.utils.NoiseLevelUtils.applyStatus
import com.example.silentspot.utils.navigateTo
import com.example.silentspot.utils.textOf
import com.example.silentspot.utils.toast
import com.example.silentspot.utils.visibleIf
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.firebase.Timestamp
import com.google.firebase.firestore.ListenerRegistration

class DashboardActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDashboardBinding
    private var studySpacesListener: ListenerRegistration? = null
    private var noiseHistoryListener: ListenerRegistration? = null

    private var currentSpaces: List<StudySpace> = emptyList()
    private var selectedSpace: StudySpace? = null
    private var selectedSpaceId: String? = null
    private var currentSpaceNames: List<String> = emptyList()
    private var activeListeningDeviceId: String? = null
    private var isAdminUser: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnLogoutHeader.setOnClickListener { confirmLogout() }

        binding.swipeRefreshDashboard.setColorSchemeResources(R.color.colorPrimary)
        binding.swipeRefreshDashboard.setOnRefreshListener { startListeningToStudySpaces() }

        // Admin actions
        binding.btnAddStudySpace.setOnClickListener { showAddStudySpaceDialog() }
        binding.btnDeleteSelectedSpace.setOnClickListener { confirmDeleteSelectedSpace() }

        loadUserProfile()
        startListeningToStudySpaces()
    }

    // Session & roles

    private fun loadUserProfile() {
        val cachedUser = AuthRepository.currentUser(this)
        applyUserRoleUi(cachedUser)

        AuthRepository.fetchProfile(this) { freshUser ->
            if (isFinishing || isDestroyed) return@fetchProfile
            applyUserRoleUi(freshUser)
        }
    }

    private fun applyUserRoleUi(user: User?) {
        val firstName = user?.displayFirstName() ?: "Student"
        isAdminUser = user?.isAdmin == true

        binding.tvDashboardGreeting.text = if (isAdminUser) "Administrator Mode" else "Good day,"
        binding.tvDashboardUserName.text = firstName
        binding.tvDashboardRoleBadge.visibleIf(isAdminUser)

        binding.layoutAdminControls.visibleIf(isAdminUser)
        binding.btnViewRoomDetails.visibleIf(isAdminUser)
        binding.btnDeleteSelectedSpace.visibleIf(isAdminUser && selectedSpace != null)
        binding.tvSelectedRoomDevice.visibleIf(isAdminUser)
    }

    // Campus overview

    private fun startListeningToStudySpaces() {
        renderDashboardState(isLoading = true)
        studySpacesListener?.remove()
        studySpacesListener = StudySpaceRepository.listenToStudySpaces(
            onUpdate = { spaces ->
                if (isFinishing || isDestroyed) return@listenToStudySpaces
                renderDashboardState(studySpaces = spaces)
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@listenToStudySpaces
                renderDashboardState()
                Snackbar.make(binding.root, errorMessage, Snackbar.LENGTH_LONG).show()
            }
        )
    }

    private fun renderDashboardState(
        studySpaces: List<StudySpace> = emptyList(),
        isLoading: Boolean = false
    ) = with(binding) {
        if (!isLoading) swipeRefreshDashboard.isRefreshing = false

        layoutDashboardLoading.visibleIf(isLoading)
        layoutDashboardEmpty.visibleIf(!isLoading && studySpaces.isEmpty())
        layoutCampusOverview.visibleIf(!isLoading && studySpaces.isNotEmpty())
        cardLiveGraphMonitor.visibleIf(!isLoading && studySpaces.isNotEmpty())
        if (isLoading) return@with

        currentSpaces = studySpaces
        if (studySpaces.isEmpty()) {
            clearSelectedSpace()
            return@with
        }

        val quietestSpace = updateCampusOverview(studySpaces)

        // Room dropdown & waveform
        updateSpaceDropdown(studySpaces)

        val existingSelection = studySpaces.find { it.id == selectedSpaceId }
        if (existingSelection != null) {
            updateSelectedSpaceSummary(existingSelection)
        } else {
            val defaultSpace = quietestSpace ?: studySpaces.first()
            selectStudySpace(defaultSpace)
        }
    }

    private fun updateCampusOverview(studySpaces: List<StudySpace>): StudySpace? = with(binding) {
        tvStatSpacesCount.text = "${studySpaces.size} Active"

        val averageDb = NoiseLevelUtils.calculateAverageNoise(studySpaces)
        if (averageDb == null) {
            tvStatAvgNoise.text = "-- dB"
            tvStatAvgNoise.setTextColor(ContextCompat.getColor(this@DashboardActivity, R.color.colorTextMuted))
        } else {
            val averageStatus = NoiseLevelUtils.classify(averageDb)
            tvStatAvgNoise.text = "${averageDb.toInt()} dB"
            tvStatAvgNoise.setTextColor(
                ContextCompat.getColor(this@DashboardActivity, NoiseLevelUtils.statusColor(averageStatus))
            )
        }

        val quietestSpace = NoiseLevelUtils.findQuietest(studySpaces)
        cardRecommendation.visibleIf(quietestSpace != null)
        tvRecommendEmpty.visibleIf(quietestSpace == null)

        if (quietestSpace != null) {
            tvRecommendName.text = quietestSpace.name
            tvRecommendDb.text = "${NoiseLevelUtils.formatDb(quietestSpace.noiseLevel)} dB"
            cardRecommendation.setOnClickListener {
                selectStudySpace(quietestSpace)
                scrollDashboard.smoothScrollTo(0, cardLiveGraphMonitor.top)
            }
        }
        return quietestSpace
    }

    private fun updateSpaceDropdown(studySpaces: List<StudySpace>) = with(binding) {
        val spaceNames = studySpaces.map { it.name }
        if (currentSpaceNames != spaceNames) {
            currentSpaceNames = spaceNames
            val adapter = ArrayAdapter(
                this@DashboardActivity,
                android.R.layout.simple_dropdown_item_1line,
                spaceNames
            )
            actvSpaceSelector.setAdapter(adapter)
            actvSpaceSelector.setOnItemClickListener { _, _, position, _ ->
                val chosenSpace = studySpaces.getOrNull(position) ?: return@setOnItemClickListener
                selectStudySpace(chosenSpace)
            }
        }
    }

    private fun clearSelectedSpace() = with(binding) {
        selectedSpace = null
        selectedSpaceId = null
        currentSpaceNames = emptyList()
        activeListeningDeviceId = null
        noiseHistoryListener?.remove()
        noiseHistoryListener = null
        btnDeleteSelectedSpace.visibleIf(false)
    }

    // Room dropdown & waveform

    private fun selectStudySpace(studySpace: StudySpace) {
        updateSelectedSpaceSummary(studySpace)
        startListeningToNoiseHistory(studySpace)
    }

    private fun updateSelectedSpaceSummary(studySpace: StudySpace) = with(binding) {
        selectedSpace = studySpace
        selectedSpaceId = studySpace.id

        if (actvSpaceSelector.text.toString() != studySpace.name) {
            actvSpaceSelector.setText(studySpace.name, false)
        }

        tvSelectedRoomName.text = studySpace.name
        tvSelectedRoomLocation.text = studySpace.location.ifEmpty { "Campus Area" }
        tvSelectedRoomDb.text = "${NoiseLevelUtils.formatDb(studySpace.noiseLevel)} dB"
        tvGraphStatusBadge.applyStatus(studySpace.noiseLevel)

        tvSelectedRoomThreshold.text = getString(R.string.label_threshold, studySpace.threshold)
        tvSelectedRoomAvailability.text =
            getString(if (studySpace.isAvailable) R.string.label_available else R.string.label_unavailable)
        tvSelectedRoomAvailability.setTextColor(
            ContextCompat.getColor(
                this@DashboardActivity,
                if (studySpace.isAvailable) R.color.colorQuiet else R.color.colorNoisy
            )
        )

        val deviceId = studySpace.resolvedDeviceId()
        tvSelectedRoomDevice.text = "Sensor: $deviceId"

        btnViewRoomDetails.visibleIf(isAdminUser)
        btnDeleteSelectedSpace.visibleIf(isAdminUser)
        tvSelectedRoomDevice.visibleIf(isAdminUser)

        if (isAdminUser) {
            btnViewRoomDetails.setOnClickListener {
                val detailIntent = Intent(this@DashboardActivity, StudySpaceDetailActivity::class.java)
                    .putExtra(Constants.EXTRA_STUDY_SPACE, studySpace)
                startActivity(detailIntent)
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.slide_out_right)
            }
        } else {
            btnViewRoomDetails.setOnClickListener(null)
        }
    }

    private fun startListeningToNoiseHistory(studySpace: StudySpace) = with(binding) {
        val deviceId = studySpace.resolvedDeviceId()
        if (activeListeningDeviceId == deviceId && noiseHistoryListener != null) {
            return@with
        }
        activeListeningDeviceId = deviceId

        noiseHistoryListener?.remove()
        noiseGraphDashboard.setData(emptyList(), studySpace.threshold)
        tvSelectedRoomGraphCaption.text = "Connecting live stream for ${studySpace.name}..."

        noiseHistoryListener = StudySpaceRepository.listenToNoiseHistory(
            deviceId = deviceId,
            limit = Constants.DEFAULT_HISTORY_LIMIT,
            onUpdate = { readings ->
                if (isFinishing || isDestroyed) return@listenToNoiseHistory
                noiseGraphDashboard.setData(readings, studySpace.threshold)
                tvSelectedRoomGraphCaption.text =
                    "Live sensor waveform (${readings.size} readings • dashed line = threshold limit):"
                if (readings.isNotEmpty()) {
                    val latestDb = readings.last().toDouble()
                    tvSelectedRoomDb.text = "${NoiseLevelUtils.formatDb(latestDb)} dB"
                    tvGraphStatusBadge.applyStatus(latestDb)
                }
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@listenToNoiseHistory
                tvSelectedRoomGraphCaption.text = "Sensor history unavailable: $errorMessage"
            }
        )
    }

    // Admin actions & logout

    private fun showAddStudySpaceDialog() {
        if (!isAdminUser) {
            toast("Administrator privileges required.")
            return
        }

        val dialogBinding = DialogAddStudySpaceBinding.inflate(LayoutInflater.from(this))
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .setPositiveButton("Add Space", null)
            .setNegativeButton("Cancel", null)
            .create()

        dialog.setOnShowListener {
            val assignedIds = currentSpaces
                .map { it.deviceId.trim() }
                .filter { it.isNotEmpty() }
                .toSet()

            StudySpaceRepository.fetchUnassignedDeviceIds(assignedIds) { availableDevices ->
                if (isFinishing || isDestroyed || !dialog.isShowing) return@fetchUnassignedDeviceIds
                if (availableDevices.isNotEmpty()) {
                    val deviceAdapter = ArrayAdapter(
                        this,
                        android.R.layout.simple_dropdown_item_1line,
                        availableDevices
                    )
                    dialogBinding.etDeviceId.setAdapter(deviceAdapter)
                    dialogBinding.tilDeviceId.helperText =
                        "${availableDevices.size} unassigned ESP32(s) detected"
                } else {
                    dialogBinding.tilDeviceId.helperText =
                        "No unassigned ESP32 detected yet — you can type the DEVICE_ID manually"
                }
            }

            val addButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            addButton.setOnClickListener {
                val spaceName = dialogBinding.etSpaceName.textOf()
                val spaceLocation = dialogBinding.etSpaceLocation.textOf()
                val deviceId = dialogBinding.etDeviceId.textOf()

                dialogBinding.tilSpaceName.error =
                    if (spaceName.isEmpty()) "Space name is required" else null
                dialogBinding.tilDeviceId.error =
                    if (deviceId.isEmpty()) "ESP32 Device ID is required" else null

                if (spaceName.isEmpty() || deviceId.isEmpty()) {
                    return@setOnClickListener
                }

                addButton.isEnabled = false

                val newSpace = StudySpace(
                    name = spaceName,
                    location = spaceLocation.ifEmpty { "Campus" },
                    deviceId = deviceId,
                    noiseLevel = Constants.DEFAULT_INITIAL_NOISE_DB,
                    threshold = Constants.DEFAULT_THRESHOLD_DB,
                    status = Constants.STATUS_QUIET,
                    isAvailable = true,
                    lastUpdated = Timestamp.now()
                )

                StudySpaceRepository.addStudySpace(
                    space = newSpace,
                    onSuccess = { createdSpaceId ->
                        if (isFinishing || isDestroyed) return@addStudySpace
                        toast("Study space '$spaceName' added and paired with '$deviceId'.")
                        selectedSpaceId = createdSpaceId
                        dialog.dismiss()
                    },
                    onError = { errorMessage ->
                        if (isFinishing || isDestroyed) return@addStudySpace
                        addButton.isEnabled = true
                        if (errorMessage.contains("already assigned", ignoreCase = true)) {
                            dialogBinding.tilDeviceId.error = errorMessage
                        } else {
                            toast("Failed to add space: $errorMessage")
                        }
                    }
                )
            }
        }

        dialog.show()
    }

    private fun confirmDeleteSelectedSpace() {
        if (!isAdminUser) {
            toast("Administrator privileges required.")
            return
        }

        val targetSpace = selectedSpace ?: run {
            toast("No study space selected to delete.")
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Delete Study Space?")
            .setMessage(
                "Are you sure you want to permanently delete '${targetSpace.name}' (${targetSpace.location}) " +
                    "and remove its ESP32 sensor mapping (${targetSpace.resolvedDeviceId()})?"
            )
            .setPositiveButton("Delete") { _, _ ->
                StudySpaceRepository.deleteStudySpace(
                    spaceId = targetSpace.id,
                    onSuccess = {
                        if (isFinishing || isDestroyed) return@deleteStudySpace
                        toast("Deleted '${targetSpace.name}'")
                        selectedSpaceId = null
                        selectedSpace = null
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

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle(R.string.title_logout_confirm)
            .setMessage(R.string.msg_logout_confirm)
            .setPositiveButton(R.string.btn_confirm) { _, _ ->
                noiseHistoryListener?.remove()
                studySpacesListener?.remove()
                AuthRepository.signOut(this)
                navigateTo(LoginActivity::class.java)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    override fun onDestroy() {
        noiseHistoryListener?.remove()
        studySpacesListener?.remove()
        activeListeningDeviceId = null
        super.onDestroy()
    }
}
