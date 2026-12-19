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
import com.example.silentspot.ui.admin.UserManagementActivity
import com.example.silentspot.ui.auth.LoginActivity
import com.example.silentspot.ui.studyspace.StudySpaceDetailActivity
import com.example.silentspot.utils.AppConstants
import com.example.silentspot.utils.NoiseLevelUtils
import com.example.silentspot.utils.NoiseLevelUtils.applyNoiseStatusToBadge
import com.example.silentspot.utils.getInputText
import com.example.silentspot.utils.openActivityAndClearBackstack
import com.example.silentspot.utils.setVisibleOrGone
import com.example.silentspot.utils.showShortToast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.firebase.Timestamp
import com.google.firebase.firestore.ListenerRegistration

class DashboardActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDashboardBinding
    private var studySpacesListener: ListenerRegistration? = null
    private var noiseHistoryListener: ListenerRegistration? = null
    private var usersListener: ListenerRegistration? = null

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

        binding.btnLogoutHeader.setOnClickListener { confirmAndSignOutUser() }

        binding.swipeRefreshDashboard.setColorSchemeResources(R.color.colorPrimary)
        binding.swipeRefreshDashboard.setOnRefreshListener { subscribeToLiveStudySpaces() }

        // Admin actions
        binding.btnManageUsers.setOnClickListener {
            startActivity(Intent(this, UserManagementActivity::class.java))
        }
        binding.btnAddStudySpace.setOnClickListener { openAddStudySpaceDialog() }
        binding.btnDeleteSelectedSpace.setOnClickListener { confirmAndDeleteSelectedSpace() }

        loadAndApplyUserProfile()
        subscribeToLiveStudySpaces()
    }

    // Session & roles
    private fun loadAndApplyUserProfile() {
        val cachedUser = AuthRepository.getSavedUserFromSession(this)
        updateRoleBasedDashboardUi(cachedUser)

        AuthRepository.refreshUserProfileFromFirestore(this) { freshUser ->
            if (isFinishing || isDestroyed) return@refreshUserProfileFromFirestore
            if (freshUser != null && !freshUser.isApproved) {
                AuthRepository.clearUserSession(this)
                showShortToast("Your account is no longer approved to access SilentSpot.")
                openActivityAndClearBackstack(LoginActivity::class.java)
                return@refreshUserProfileFromFirestore
            }
            updateRoleBasedDashboardUi(freshUser)
        }
    }

    private fun updateRoleBasedDashboardUi(user: User?) {
        val firstName = user?.getDisplayFirstName() ?: "Student"
        isAdminUser = user?.isAdmin == true

        binding.tvDashboardGreeting.text = if (isAdminUser) "Administrator Mode" else "Good day,"
        binding.tvDashboardUserName.text = firstName
        binding.tvDashboardRoleBadge.setVisibleOrGone(isAdminUser)

        binding.layoutAdminControls.setVisibleOrGone(isAdminUser)
        binding.btnViewRoomDetails.setVisibleOrGone(isAdminUser)
        binding.btnDeleteSelectedSpace.setVisibleOrGone(isAdminUser && selectedSpace != null)
        binding.tvSelectedRoomDevice.setVisibleOrGone(isAdminUser)

        if (isAdminUser) {
            subscribeToPendingUsersCount()
        } else {
            usersListener?.remove()
            usersListener = null
        }
    }

    private fun subscribeToPendingUsersCount() {
        if (usersListener != null) return
        usersListener = AuthRepository.observeUsersFromFirestore(
            onUpdate = { users ->
                if (isFinishing || isDestroyed) return@observeUsersFromFirestore
                val pendingCount = users.count { it.isPendingApproval }
                binding.btnManageUsers.text = if (pendingCount > 0) "Users ($pendingCount)" else "Users"
            },
            onError = {
                if (isFinishing || isDestroyed) return@observeUsersFromFirestore
                binding.btnManageUsers.text = "Users"
            }
        )
    }

    // Campus overview
    private fun subscribeToLiveStudySpaces() {
        renderDashboardSections(isLoading = true)
        studySpacesListener?.remove()
        studySpacesListener = StudySpaceRepository.observeStudySpacesFromFirestore(
            onUpdate = { spaces ->
                if (isFinishing || isDestroyed) return@observeStudySpacesFromFirestore
                renderDashboardSections(studySpaces = spaces)
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@observeStudySpacesFromFirestore
                renderDashboardSections()
                Snackbar.make(binding.root, errorMessage, Snackbar.LENGTH_LONG).show()
            }
        )
    }

    private fun renderDashboardSections(
        studySpaces: List<StudySpace> = emptyList(),
        isLoading: Boolean = false
    ) = with(binding) {
        if (!isLoading) swipeRefreshDashboard.isRefreshing = false

        layoutDashboardLoading.setVisibleOrGone(isLoading)
        layoutDashboardEmpty.setVisibleOrGone(!isLoading && studySpaces.isEmpty())
        layoutCampusOverview.setVisibleOrGone(!isLoading && studySpaces.isNotEmpty())
        cardLiveGraphMonitor.setVisibleOrGone(!isLoading && studySpaces.isNotEmpty())
        if (isLoading) return@with

        currentSpaces = studySpaces
        if (studySpaces.isEmpty()) {
            resetSelectedStudySpace()
            return@with
        }

        val quietestSpace = renderCampusOverviewCards(studySpaces)
        populateStudySpaceDropdown(studySpaces)

        val existingSelection = studySpaces.find { it.id == selectedSpaceId }
        if (existingSelection != null) {
            renderSelectedSpaceCard(existingSelection)
        } else {
            val defaultSpace = quietestSpace ?: studySpaces.first()
            selectSpaceAndStartWaveform(defaultSpace)
        }
    }

    private fun renderCampusOverviewCards(studySpaces: List<StudySpace>): StudySpace? = with(binding) {
        tvStatSpacesCount.text = "${studySpaces.size} Active"

        val averageDb = NoiseLevelUtils.calculateCampusAverageDb(studySpaces)
        if (averageDb == null) {
            tvStatAvgNoise.text = "-- dB"
            tvStatAvgNoise.setTextColor(ContextCompat.getColor(this@DashboardActivity, R.color.colorTextMuted))
        } else {
            val averageStatus = NoiseLevelUtils.getNoiseStatusLabel(averageDb)
            tvStatAvgNoise.text = "${averageDb.toInt()} dB"
            tvStatAvgNoise.setTextColor(
                ContextCompat.getColor(this@DashboardActivity, NoiseLevelUtils.getStatusColorRes(averageStatus))
            )
        }

        val quietestSpace = NoiseLevelUtils.findQuietestAvailableSpace(studySpaces)
        cardRecommendation.setVisibleOrGone(quietestSpace != null)
        tvRecommendEmpty.setVisibleOrGone(quietestSpace == null)

        if (quietestSpace != null) {
            tvRecommendName.text = quietestSpace.name
            tvRecommendDb.text = "${NoiseLevelUtils.formatDbToText(quietestSpace.noiseLevel)} dB"
            cardRecommendation.setOnClickListener {
                selectSpaceAndStartWaveform(quietestSpace)
                scrollDashboard.smoothScrollTo(0, cardLiveGraphMonitor.top)
            }
        }
        return quietestSpace
    }

    private fun populateStudySpaceDropdown(studySpaces: List<StudySpace>) = with(binding) {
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
                selectSpaceAndStartWaveform(chosenSpace)
            }
        }
    }

    private fun resetSelectedStudySpace() = with(binding) {
        selectedSpace = null
        selectedSpaceId = null
        currentSpaceNames = emptyList()
        activeListeningDeviceId = null
        noiseHistoryListener?.remove()
        noiseHistoryListener = null
        btnDeleteSelectedSpace.setVisibleOrGone(false)
    }

    // Room dropdown & waveform
    private fun selectSpaceAndStartWaveform(studySpace: StudySpace) {
        renderSelectedSpaceCard(studySpace)
        subscribeToSelectedSpaceWaveform(studySpace)
    }

    private fun renderSelectedSpaceCard(studySpace: StudySpace) = with(binding) {
        selectedSpace = studySpace
        selectedSpaceId = studySpace.id

        if (actvSpaceSelector.text.toString() != studySpace.name) {
            actvSpaceSelector.setText(studySpace.name, false)
        }

        tvSelectedRoomName.text = studySpace.name
        tvSelectedRoomLocation.text = studySpace.location.ifEmpty { "Campus Area" }
        tvSelectedRoomDb.text = "${NoiseLevelUtils.formatDbToText(studySpace.noiseLevel)} dB"
        tvGraphStatusBadge.applyNoiseStatusToBadge(studySpace.noiseLevel)

        tvSelectedRoomThreshold.text = getString(R.string.label_threshold, studySpace.threshold)
        tvSelectedRoomAvailability.text =
            getString(if (studySpace.isAvailable) R.string.label_available else R.string.label_unavailable)
        tvSelectedRoomAvailability.setTextColor(
            ContextCompat.getColor(
                this@DashboardActivity,
                if (studySpace.isAvailable) R.color.colorQuiet else R.color.colorNoisy
            )
        )

        val deviceId = studySpace.getAssignedDeviceIdOrDefault()
        tvSelectedRoomDevice.text = "Sensor: $deviceId"

        btnViewRoomDetails.setVisibleOrGone(isAdminUser)
        btnDeleteSelectedSpace.setVisibleOrGone(isAdminUser)
        tvSelectedRoomDevice.setVisibleOrGone(isAdminUser)

        if (isAdminUser) {
            btnViewRoomDetails.setOnClickListener {
                val detailIntent = Intent(this@DashboardActivity, StudySpaceDetailActivity::class.java)
                    .putExtra(AppConstants.EXTRA_STUDY_SPACE, studySpace)
                startActivity(detailIntent)
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.slide_out_right)
            }
        } else {
            btnViewRoomDetails.setOnClickListener(null)
        }
    }

    private fun subscribeToSelectedSpaceWaveform(studySpace: StudySpace) = with(binding) {
        val deviceId = studySpace.getAssignedDeviceIdOrDefault()
        if (activeListeningDeviceId == deviceId && noiseHistoryListener != null) {
            return@with
        }
        activeListeningDeviceId = deviceId

        noiseHistoryListener?.remove()
        noiseGraphDashboard.updateWaveformData(emptyList(), studySpace.threshold)
        tvSelectedRoomGraphCaption.text = "Connecting live stream for ${studySpace.name}..."

        noiseHistoryListener = StudySpaceRepository.observeNoiseHistoryFromFirestore(
            deviceId = deviceId,
            limit = AppConstants.DEFAULT_HISTORY_LIMIT,
            onUpdate = { readings ->
                if (isFinishing || isDestroyed) return@observeNoiseHistoryFromFirestore
                noiseGraphDashboard.updateWaveformData(readings, studySpace.threshold)
                tvSelectedRoomGraphCaption.text =
                    "Live sensor waveform (${readings.size} readings • dashed line = threshold limit):"
                if (readings.isNotEmpty()) {
                    val latestDb = readings.last().toDouble()
                    tvSelectedRoomDb.text = "${NoiseLevelUtils.formatDbToText(latestDb)} dB"
                    tvGraphStatusBadge.applyNoiseStatusToBadge(latestDb)
                }
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@observeNoiseHistoryFromFirestore
                tvSelectedRoomGraphCaption.text = "Sensor history unavailable: $errorMessage"
            }
        )
    }

    // Admin actions & logout
    private fun openAddStudySpaceDialog() {
        if (!isAdminUser) {
            showShortToast("Administrator privileges required.")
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

            StudySpaceRepository.getUnassignedEsp32IdsFromFirestore(assignedIds) { availableDevices ->
                if (isFinishing || isDestroyed || !dialog.isShowing) return@getUnassignedEsp32IdsFromFirestore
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
                val spaceName = dialogBinding.etSpaceName.getInputText()
                val spaceLocation = dialogBinding.etSpaceLocation.getInputText()
                val deviceId = dialogBinding.etDeviceId.getInputText()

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
                    noiseLevel = AppConstants.DEFAULT_INITIAL_NOISE_DB,
                    threshold = AppConstants.DEFAULT_THRESHOLD_DB,
                    status = AppConstants.STATUS_QUIET,
                    isAvailable = true,
                    lastUpdated = Timestamp.now()
                )

                StudySpaceRepository.createStudySpaceInFirestore(
                    space = newSpace,
                    onSuccess = { createdSpaceId ->
                        if (isFinishing || isDestroyed) return@createStudySpaceInFirestore
                        showShortToast("Study space '$spaceName' added and paired with '$deviceId'.")
                        selectedSpaceId = createdSpaceId
                        dialog.dismiss()
                    },
                    onError = { errorMessage ->
                        if (isFinishing || isDestroyed) return@createStudySpaceInFirestore
                        addButton.isEnabled = true
                        if (errorMessage.contains("already assigned", ignoreCase = true)) {
                            dialogBinding.tilDeviceId.error = errorMessage
                        } else {
                            showShortToast("Failed to add space: $errorMessage")
                        }
                    }
                )
            }
        }

        dialog.show()
    }

    private fun confirmAndDeleteSelectedSpace() {
        if (!isAdminUser) {
            showShortToast("Administrator privileges required.")
            return
        }

        val targetSpace = selectedSpace ?: run {
            showShortToast("No study space selected to delete.")
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Delete Study Space?")
            .setMessage(
                "Are you sure you want to permanently delete '${targetSpace.name}' (${targetSpace.location}) " +
                    "and remove its ESP32 sensor mapping (${targetSpace.getAssignedDeviceIdOrDefault()})?"
            )
            .setPositiveButton("Delete") { _, _ ->
                StudySpaceRepository.deleteStudySpaceFromFirestore(
                    spaceId = targetSpace.id,
                    onSuccess = {
                        if (isFinishing || isDestroyed) return@deleteStudySpaceFromFirestore
                        showShortToast("Deleted '${targetSpace.name}'")
                        selectedSpaceId = null
                        selectedSpace = null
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

    private fun confirmAndSignOutUser() {
        AlertDialog.Builder(this)
            .setTitle(R.string.title_logout_confirm)
            .setMessage(R.string.msg_logout_confirm)
            .setPositiveButton(R.string.btn_confirm) { _, _ ->
                noiseHistoryListener?.remove()
                studySpacesListener?.remove()
                usersListener?.remove()
                AuthRepository.clearUserSession(this)
                openActivityAndClearBackstack(LoginActivity::class.java)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    override fun onDestroy() {
        noiseHistoryListener?.remove()
        studySpacesListener?.remove()
        usersListener?.remove()
        activeListeningDeviceId = null
        super.onDestroy()
    }
}
