package com.example.silentspot.data.model

import android.os.Parcelable
import com.example.silentspot.utils.AppConstants
import com.google.firebase.Timestamp
import com.google.firebase.firestore.PropertyName
import kotlinx.parcelize.Parcelize

@Parcelize
data class StudySpace(
    val id: String = "",
    val name: String = "",
    val location: String = "",
    val noiseLevel: Double = 0.0,
    val threshold: Int = AppConstants.DEFAULT_THRESHOLD_DB,
    val status: String = AppConstants.STATUS_QUIET,
    val deviceId: String = "",
    val lastUpdated: Timestamp? = null,
    @get:PropertyName("isAvailable") @set:PropertyName("isAvailable")
    var isAvailable: Boolean = true
) : Parcelable {

    fun getAssignedDeviceIdOrDefault(): String = deviceId.trim().ifEmpty { AppConstants.DEFAULT_DEVICE_ID }
}
