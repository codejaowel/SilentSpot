package com.example.silentspot.data.repository

import android.util.Log
import com.example.silentspot.data.model.DeviceLog
import com.example.silentspot.data.model.StudySpace
import com.example.silentspot.utils.AppConstants
import com.example.silentspot.utils.NoiseLevelUtils
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query

object StudySpaceRepository {

    private const val TAG = "StudySpaceRepository"

    private val firestore get() = FirebaseFirestore.getInstance()

    // Firebase study spaces
    fun observeStudySpacesFromFirestore(
        onUpdate: (List<StudySpace>) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration =
        firestore.collection(AppConstants.COLLECTION_STUDY_SPACES)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(buildFirestoreErrorMessage(error, "Could not load study spaces. Please check your connection."))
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

    fun createStudySpaceInFirestore(
        space: StudySpace,
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val trimmedName = space.name.trim()
        val trimmedDeviceId = space.deviceId.trim()
        if (trimmedName.isEmpty()) {
            onError("Study space name cannot be empty.")
            return
        }
        if (trimmedDeviceId.isEmpty()) {
            onError("ESP32 Device ID cannot be empty.")
            return
        }

        val spacesCollection = firestore.collection(AppConstants.COLLECTION_STUDY_SPACES)
        spacesCollection.whereEqualTo(AppConstants.FIELD_DEVICE_ID, trimmedDeviceId)
            .limit(1)
            .get()
            .addOnSuccessListener { existingSpaces ->
                if (!existingSpaces.isEmpty) {
                    onError("Device '$trimmedDeviceId' is already assigned to another study space.")
                    return@addOnSuccessListener
                }

                val documentRef = spacesCollection.document()
                val payload = hashMapOf(
                    AppConstants.FIELD_NAME to trimmedName,
                    AppConstants.FIELD_LOCATION to space.location.trim().ifEmpty { "Campus" },
                    AppConstants.FIELD_DEVICE_ID to trimmedDeviceId,
                    AppConstants.FIELD_NOISE_LEVEL to space.noiseLevel,
                    AppConstants.FIELD_THRESHOLD to space.threshold,
                    AppConstants.FIELD_STATUS to NoiseLevelUtils.getNoiseStatusLabel(space.noiseLevel),
                    AppConstants.FIELD_IS_AVAILABLE to space.isAvailable,
                    AppConstants.FIELD_LAST_UPDATED to (space.lastUpdated ?: Timestamp.now())
                )

                documentRef.set(payload)
                    .addOnSuccessListener { onSuccess(documentRef.id) }
                    .addOnFailureListener { exception ->
                        onError(buildFirestoreErrorMessage(exception, "Failed to add study space."))
                    }
            }
            .addOnFailureListener { exception ->
                onError(buildFirestoreErrorMessage(exception, "Failed to verify device assignment."))
            }
    }

    // Firebase ESP32 devices
    fun getUnassignedEsp32IdsFromFirestore(
        assignedDeviceIds: Set<String>,
        onResult: (List<String>) -> Unit
    ) {
        firestore.collection(AppConstants.COLLECTION_ESP32_DEVICES)
            .get()
            .addOnSuccessListener { snapshot ->
                val availableIds = snapshot.documents
                    .mapNotNull { document ->
                        document.id.ifBlank { document.getString(AppConstants.FIELD_DEVICE_ID).orEmpty() }
                            .trim()
                            .ifEmpty { null }
                    }
                    .filterNot { it in assignedDeviceIds }
                    .distinct()
                    .sorted()
                onResult(availableIds)
            }
            .addOnFailureListener { exception ->
                Log.w(TAG, "Could not fetch ESP32 device list for dropdown", exception)
                onResult(emptyList())
            }
    }

    fun deleteStudySpaceFromFirestore(
        spaceId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (spaceId.isBlank()) {
            onError("Invalid study space ID.")
            return
        }

        firestore.collection(AppConstants.COLLECTION_STUDY_SPACES).document(spaceId).delete()
            .addOnSuccessListener { onSuccess() }
            .addOnFailureListener { exception ->
                onError(buildFirestoreErrorMessage(exception, "Failed to delete study space."))
            }
    }

    // Firebase hardware logs
    fun observeDeviceLogsFromFirestore(
        deviceId: String,
        limit: Long = AppConstants.DEFAULT_LOG_LIMIT,
        onUpdate: (List<DeviceLog>) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration {
        val resolvedId = deviceId.trim().ifEmpty { AppConstants.DEFAULT_DEVICE_ID }
        return firestore.collection(AppConstants.COLLECTION_ESP32_DEVICES)
            .document(resolvedId)
            .collection(AppConstants.SUBCOLLECTION_LOGS)
            .orderBy(AppConstants.FIELD_LOG_NUMBER, Query.Direction.DESCENDING)
            .limit(limit)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(buildFirestoreErrorMessage(error, "Unable to read hardware logs."))
                    return@addSnapshotListener
                }
                val parsedLogs = snapshot?.documents.orEmpty().map(::convertDocumentToDeviceLog)
                onUpdate(parsedLogs)
            }
    }

    // Firebase noise history
    fun observeNoiseHistoryFromFirestore(
        deviceId: String,
        limit: Long = AppConstants.DEFAULT_HISTORY_LIMIT,
        onUpdate: (List<Float>) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration {
        val resolvedId = deviceId.trim().ifEmpty { AppConstants.DEFAULT_DEVICE_ID }
        return firestore.collection(AppConstants.COLLECTION_ESP32_DEVICES)
            .document(resolvedId)
            .collection(AppConstants.SUBCOLLECTION_LOGS)
            .orderBy(AppConstants.FIELD_LOG_NUMBER, Query.Direction.DESCENDING)
            .limit(limit)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(buildFirestoreErrorMessage(error, "Unable to load noise history."))
                    return@addSnapshotListener
                }
                val readingsOldestFirst = snapshot?.documents.orEmpty()
                    .mapNotNull { document ->
                        document.getDouble(AppConstants.FIELD_NOISE_LEVEL)?.toFloat()
                    }
                    .reversed()
                onUpdate(readingsOldestFirst)
            }
    }

    private fun convertDocumentToDeviceLog(document: DocumentSnapshot): DeviceLog = DeviceLog(
        documentId = document.id,
        logNumber = document.getLong(AppConstants.FIELD_LOG_NUMBER) ?: 0L,
        status = document.getString(AppConstants.FIELD_STATUS) ?: "ONLINE",
        noiseLevel = document.getDouble(AppConstants.FIELD_NOISE_LEVEL),
        rawVolts = document.getDouble(AppConstants.FIELD_RAW_VOLTS),
        sensorPin = document.getLong(AppConstants.FIELD_SENSOR_PIN),
        connectedNetwork = document.getString(AppConstants.FIELD_CONNECTED_NETWORK) ?: "WiFi",
        wifiRssi = document.getLong(AppConstants.FIELD_WIFI_RSSI) ?: 0L,
        uptimeSeconds = document.getLong(AppConstants.FIELD_UPTIME_SECONDS) ?: 0L,
        ipAddress = document.getString(AppConstants.FIELD_IP_ADDRESS) ?: "0.0.0.0"
    )

    private fun buildFirestoreErrorMessage(error: Exception, fallbackMessage: String): String {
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
