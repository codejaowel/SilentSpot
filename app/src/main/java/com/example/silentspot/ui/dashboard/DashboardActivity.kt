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

/**
 * Main SilentSpot dashboard shared by students and administrators.
 *
 * Execution Flow:
 * 1. Loads user session via `AuthRepository` and toggles student/admin UI permissions.
 * 2. Subscribes to live study spaces from `StudySpaceRepository.listenToStudySpaces()`.
 * 3. Renders campus overview stats (active count, average dB, quietest recommended room) above the graph.
 * 4. Populates the room dropdown selector below the graph and connects a live waveform stream (`listenToNoiseHistory`).
 * 5. Allows admins to add/delete study spaces or open `StudySpaceDetailActivity` for hardware diagnostics.
 */
class DashboardActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDashboardBinding
    private var studySpacesListener: ListenerRegistration? = null
    private var noiseHistoryListener: ListenerRegistration? = null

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

        // Admin Management Actions
        binding.btnAddStudySpace.setOnClickListener { showAddStudySpaceDialog() }
        binding.btnDeleteSelectedSpace.setOnClickListener { confirmDeleteSelectedSpace() }

        loadUserProfile()
        startListeningToStudySpaces()
    }

    // -------------------------------------------------------------------------
    // User Session & Role-Based Access UI
    // -------------------------------------------------------------------------

    /**
     * PURPOSE: Loads the signed-in user's profile and refreshes role state from Firestore.
     * INPUT: No parameters.
     * PROCESS: Immediately applies cached session via `AuthRepository.currentUser()`, then refreshes asynchronously with `AuthRepository.fetchProfile()`.
     * OUTPUT: Updates greeting header and admin control visibility.
     * CALLS: AuthRepository.currentUser(), AuthRepository.fetchProfile(), and applyUserRoleUi().
     */
    private fun loadUserProfile() {
        val cachedUser = AuthRepository.currentUser(this)
        applyUserRoleUi(cachedUser)

        AuthRepository.fetchProfile(this) { freshUser ->
            if (isFinishing || isDestroyed) return@fetchProfile
            applyUserRoleUi(freshUser)
        }
    }

    /**
     * PURPOSE: Configures header greeting and toggles admin-only buttons based on the user's role.
     * INPUT: Nullable `user` object.
     * PROCESS: Resolves display name, sets `isAdminUser`, and shows/hides Add Space, View Details, Delete Space, and Sensor ID views.
     * OUTPUT: Mutates dashboard header and admin control visibility.
     * CALLS: User.displayFirstName(), User.isAdmin, and View.visibleIf().
     */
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

    // -------------------------------------------------------------------------
    // Live Study Spaces Feed & Overview Stats
    // -------------------------------------------------------------------------

    /**
     * PURPOSE: Starts listening to real-time updates for all Firestore `studySpaces`.
     * INPUT: No parameters.
     * PROCESS: Shows loading indicator, detaches any prior listener, and attaches `StudySpaceRepository.listenToStudySpaces()`.
     * OUTPUT: Feeds live sorted space lists into `renderDashboardState()`.
     * CALLS: StudySpaceRepository.listenToStudySpaces() and renderDashboardState().
     */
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

    /**
     * PURPOSE: Renders loading, empty, or active dashboard sections from the latest study space list.
     * INPUT: `studySpaces` list and `isLoading` flag.
     * PROCESS: Toggles loading/empty/content views, updates campus overview metrics, updates the room selector dropdown, and refreshes the active room display without disrupting an ongoing stream.
     * OUTPUT: Updates all visible dashboard widgets.
     * CALLS: updateCampusOverview(), updateSpaceDropdown(), selectStudySpace(), and updateSelectedSpaceSummary().
     */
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

        if (studySpaces.isEmpty()) {
            clearSelectedSpace()
            return@with
        }

        // 1. Campus-wide Overview Stats (Placed ABOVE the graph)
        val quietestSpace = updateCampusOverview(studySpaces)

        // 2. Setup Dropdown Selector for All Spaces (Placed BELOW the graph)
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

    // -------------------------------------------------------------------------
    // Room Selection & Live Noise Waveform Stream
    // -------------------------------------------------------------------------

    /**
     * PURPOSE: Switches the live graph monitor card to display a chosen study space.
     * INPUT: `studySpace` selected by the user or chosen as default.
     * PROCESS: Updates selected room labels and attaches `listenToNoiseHistory()` only if the device ID changed or no listener is active (preventing ANR listener churn).
     * OUTPUT: Updates room stats card and connects live sensor waveform updates.
     * CALLS: updateSelectedSpaceSummary() and startListeningToNoiseHistory().
     */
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

    // -------------------------------------------------------------------------
    // Admin Space Management (Add / Delete) & Logout
    // -------------------------------------------------------------------------

    /**
     * PURPOSE: Opens the admin dialog to register a new study space and ESP32 sensor device.
     * INPUT: No parameters (requires `isAdminUser == true`).
     * PROCESS: Validates admin privilege, inflates `dialog_add_study_space.xml`, validates non-empty space name, and saves via `StudySpaceRepository.addStudySpace()` with default 60 dB threshold.
     * OUTPUT: Creates the document in Firestore and selects the newly created room on success.
     * CALLS: StudySpaceRepository.addStudySpace(), DialogAddStudySpaceBinding.
     */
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
            val createButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            createButton.setOnClickListener {
                val spaceName = dialogBinding.etSpaceName.textOf()
                val spaceLocation = dialogBinding.etSpaceLocation.textOf()
                val deviceId = dialogBinding.etDeviceId.textOf()
                    .ifEmpty { "esp32_sensor_${System.currentTimeMillis() % 1000}" }

                if (spaceName.isEmpty()) {
                    dialogBinding.tilSpaceName.error = "Space name is required"
                    return@setOnClickListener
                }
                dialogBinding.tilSpaceName.error = null
                createButton.isEnabled = false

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
                        toast("Study space '$spaceName' created successfully.")
                        selectedSpaceId = createdSpaceId
                        dialog.dismiss()
                    },
                    onError = { errorMessage ->
                        if (isFinishing || isDestroyed) return@addStudySpace
                        createButton.isEnabled = true
                        toast("Failed to create space: $errorMessage")
                    }
                )
            }
        }

        dialog.show()
    }

    /**
     * PURPOSE: Prompts the administrator to permanently delete the currently selected study space.
     * INPUT: Uses `selectedSpace` currently displayed on the graph card.
     * PROCESS: Verifies admin permission and non-null selection, shows confirmation dialog, and calls `StudySpaceRepository.deleteStudySpace()`.
     * OUTPUT: Removes the document from Firestore and resets selection state.
     * CALLS: StudySpaceRepository.deleteStudySpace().
     */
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
