package com.example.silentspot.data.repository

import android.util.Log
import com.example.silentspot.data.model.DeviceLog
import com.example.silentspot.data.model.StudySpace
import com.example.silentspot.utils.Constants
import com.example.silentspot.utils.NoiseLevelUtils
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query

/**
 * Provides all Firestore data operations for monitored campus study spaces and
 * ESP32 hardware telemetry logs (`studySpaces` and `esp32s/{deviceId}/logs`).
 */
object StudySpaceRepository {

    private const val TAG = "StudySpaceRepository"

    private val firestore get() = FirebaseFirestore.getInstance()

    /**
     * PURPOSE: Subscribes to live updates of all registered study spaces in Firestore.
     * INPUT: `onUpdate(List<StudySpace>)` callback and `onError(String)` callback.
     * PROCESS: Attaches a Firestore snapshot listener to `studySpaces`, converts documents safely into `StudySpace` objects, and sorts them quietest first.
     * OUTPUT: Returns a `ListenerRegistration` that the caller must remove in `onDestroy()`.
     * CALLS: Firestore `studySpaces` collection and `StudySpace` model.
     */
    fun listenToStudySpaces(
        onUpdate: (List<StudySpace>) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration =
        firestore.collection(Constants.COLLECTION_STUDY_SPACES)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(formatFirestoreError(error, "Could not load study spaces. Please check your connection."))
                    return@addSnapshotListener
                }

                val studySpaces = snapshot?.documents.orEmpty().mapNotNull { document ->
                    try {
                        document.toObject(StudySpace::class.java)?.copy(id = document.id)
                    } catch (exception: Exception) {
                        Log.w(TAG, "Skipping malformed studySpace document: ${document.id}", exception)
                        null
                    }
                }
                onUpdate(studySpaces.sortedBy { it.noiseLevel })
            }

    /**
     * PURPOSE: Registers a new study space and its mapped ESP32 device ID in Firestore (Admin only).
     * INPUT: `space` (`StudySpace` details), `onSuccess(String)` with created doc ID, and `onError(String)`.
     * PROCESS: Validates non-blank space name, builds the Firestore document map matching the app schema, and writes it to `studySpaces`.
     * OUTPUT: Calls `onSuccess(newDocumentId)` or `onError(message)`.
     * CALLS: Firestore `studySpaces` collection and `NoiseLevelUtils.classify()`.
     */
    fun addStudySpace(
        space: StudySpace,
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val trimmedName = space.name.trim()
        if (trimmedName.isEmpty()) {
            onError("Study space name cannot be empty.")
            return
        }

        val documentRef = firestore.collection(Constants.COLLECTION_STUDY_SPACES).document()
        val payload = hashMapOf(
            Constants.FIELD_NAME to trimmedName,
            Constants.FIELD_LOCATION to space.location.trim().ifEmpty { "Campus" },
            Constants.FIELD_DEVICE_ID to space.resolvedDeviceId(),
            Constants.FIELD_NOISE_LEVEL to space.noiseLevel,
            Constants.FIELD_THRESHOLD to space.threshold,
            Constants.FIELD_STATUS to NoiseLevelUtils.classify(space.noiseLevel),
            Constants.FIELD_IS_AVAILABLE to space.isAvailable,
            Constants.FIELD_LAST_UPDATED to (space.lastUpdated ?: Timestamp.now())
        )

        documentRef.set(payload)
            .addOnSuccessListener { onSuccess(documentRef.id) }
            .addOnFailureListener { exception ->
                onError(formatFirestoreError(exception, "Failed to add study space."))
            }
    }

    /**
     * PURPOSE: Deletes a registered study space document from Firestore (Admin only).
     * INPUT: `spaceId` document ID, `onSuccess()`, and `onError(String)`.
     * PROCESS: Validates non-blank `spaceId` and deletes the corresponding document from `studySpaces`.
     * OUTPUT: Calls `onSuccess()` or `onError(message)`.
     * CALLS: Firestore `studySpaces` collection.
     */
    fun deleteStudySpace(
        spaceId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (spaceId.isBlank()) {
            onError("Invalid study space ID.")
            return
        }

        firestore.collection(Constants.COLLECTION_STUDY_SPACES).document(spaceId).delete()
            .addOnSuccessListener { onSuccess() }
            .addOnFailureListener { exception ->
                onError(formatFirestoreError(exception, "Failed to delete study space."))
            }
    }

    /**
     * PURPOSE: Streams the latest ESP32 hardware telemetry logs for an administrator diagnostics view.
     * INPUT: `deviceId`, `limit` (default 8 entries), `onUpdate(List<DeviceLog>)`, and `onError(String)`.
     * PROCESS: Listens to `esp32s/{deviceId}/logs` ordered by `logNumber` descending and parses each document into a `DeviceLog`.
     * OUTPUT: Returns a `ListenerRegistration` that must be removed when leaving the screen.
     * CALLS: Firestore `esp32s/{deviceId}/logs` subcollection and `parseDeviceLog()`.
     */
    fun listenToDeviceLogs(
        deviceId: String,
        limit: Long = Constants.DEFAULT_LOG_LIMIT,
        onUpdate: (List<DeviceLog>) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration {
        val resolvedId = deviceId.trim().ifEmpty { Constants.DEFAULT_DEVICE_ID }
        return firestore.collection(Constants.COLLECTION_ESP32_DEVICES)
            .document(resolvedId)
            .collection(Constants.SUBCOLLECTION_LOGS)
            .orderBy(Constants.FIELD_LOG_NUMBER, Query.Direction.DESCENDING)
            .limit(limit)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(formatFirestoreError(error, "Unable to read hardware logs."))
                    return@addSnapshotListener
                }
                val parsedLogs = snapshot?.documents.orEmpty().map(::parseDeviceLog)
                onUpdate(parsedLogs)
            }
    }

    /**
     * PURPOSE: Streams recent ambient decibel readings for plotting the live waveform graph.
     * INPUT: `deviceId`, `limit` (default 30 points), `onUpdate(List<Float>)`, and `onError(String)`.
     * PROCESS: Queries `esp32s/{deviceId}/logs` ordered newest-first, extracts `noiseLevel`, and reverses the list so the graph plots oldest-to-newest left-to-right.
     * OUTPUT: Returns a `ListenerRegistration` for lifecycle cleanup.
     * CALLS: Firestore `esp32s/{deviceId}/logs` subcollection.
     */
    fun listenToNoiseHistory(
        deviceId: String,
        limit: Long = Constants.DEFAULT_HISTORY_LIMIT,
        onUpdate: (List<Float>) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration {
        val resolvedId = deviceId.trim().ifEmpty { Constants.DEFAULT_DEVICE_ID }
        return firestore.collection(Constants.COLLECTION_ESP32_DEVICES)
            .document(resolvedId)
            .collection(Constants.SUBCOLLECTION_LOGS)
            .orderBy(Constants.FIELD_LOG_NUMBER, Query.Direction.DESCENDING)
            .limit(limit)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(formatFirestoreError(error, "Unable to load noise history."))
                    return@addSnapshotListener
                }
                val readingsOldestFirst = snapshot?.documents.orEmpty()
                    .mapNotNull { document ->
                        document.getDouble(Constants.FIELD_NOISE_LEVEL)?.toFloat()
                    }
                    .reversed()
                onUpdate(readingsOldestFirst)
            }
    }

    private fun parseDeviceLog(document: DocumentSnapshot): DeviceLog = DeviceLog(
        documentId = document.id,
        logNumber = document.getLong(Constants.FIELD_LOG_NUMBER) ?: 0L,
        status = document.getString(Constants.FIELD_STATUS) ?: "ONLINE",
        noiseLevel = document.getDouble(Constants.FIELD_NOISE_LEVEL),
        rawVolts = document.getDouble(Constants.FIELD_RAW_VOLTS),
        connectedNetwork = document.getString(Constants.FIELD_CONNECTED_NETWORK) ?: "WiFi",
        wifiRssi = document.getLong(Constants.FIELD_WIFI_RSSI) ?: 0L,
        uptimeSeconds = document.getLong(Constants.FIELD_UPTIME_SECONDS) ?: 0L,
        ipAddress = document.getString(Constants.FIELD_IP_ADDRESS) ?: "0.0.0.0",
        mic1Db = document.getDouble(Constants.FIELD_MIC1_DB),
        mic1Volts = document.getDouble(Constants.FIELD_MIC1_VOLTS),
        mic1Status = document.getString(Constants.FIELD_MIC1_STATUS),
        mic2Db = document.getDouble(Constants.FIELD_MIC2_DB),
        mic2Volts = document.getDouble(Constants.FIELD_MIC2_VOLTS),
        mic2Status = document.getString(Constants.FIELD_MIC2_STATUS),
        combineMethod = document.getString(Constants.FIELD_COMBINE_METHOD)
    )

    private fun formatFirestoreError(error: Exception, fallbackMessage: String): String {
        Log.e(TAG, fallbackMessage, error)
        val rawMessage = error.message.orEmpty()
        return when {
            rawMessage.contains("PERMISSION_DENIED", ignoreCase = true) ->
                "Permission denied while accessing Firestore."
            rawMessage.contains("UNAVAILABLE", ignoreCase = true) ->
                "Network unavailable. Please check your internet connection."
            else -> error.localizedMessage ?: fallbackMessage
        }
    }
}
