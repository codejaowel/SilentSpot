package com.example.silentspot.data.model

import android.os.Parcelable
import com.example.silentspot.utils.Constants
import com.google.firebase.Timestamp
import com.google.firebase.firestore.PropertyName
import kotlinx.parcelize.Parcelize

/**
 * Represents a monitored campus study space stored in the Firestore `studySpaces` collection.
 *
 * Implements Parcelable so it can be passed safely from DashboardActivity to
 * StudySpaceDetailActivity via Intent extras.
 */
@Parcelize
data class StudySpace(
    val id: String = "",
    val name: String = "",
    val location: String = "",
    val noiseLevel: Double = 0.0,
    val threshold: Int = Constants.DEFAULT_THRESHOLD_DB,
    val status: String = Constants.STATUS_QUIET,
    val deviceId: String = "",
    val lastUpdated: Timestamp? = null,
    @get:PropertyName("isAvailable") @set:PropertyName("isAvailable")
    var isAvailable: Boolean = true
) : Parcelable {

    /**
     * PURPOSE: Returns a valid ESP32 hardware device ID for querying logs and noise history.
     * INPUT: Uses this study space's `deviceId`.
     * PROCESS: Returns `deviceId` if non-blank; otherwise falls back to `Constants.DEFAULT_DEVICE_ID`.
     * OUTPUT: Non-empty ESP32 device identifier string.
     * CALLS: Constants.DEFAULT_DEVICE_ID.
     */
    fun resolvedDeviceId(): String = deviceId.trim().ifEmpty { Constants.DEFAULT_DEVICE_ID }
}
