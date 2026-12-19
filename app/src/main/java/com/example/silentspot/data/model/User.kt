package com.example.silentspot.data.model

import com.example.silentspot.utils.AppConstants
import com.google.firebase.Timestamp

data class User(
    val uid: String = "",
    val firstName: String = "",
    val middleName: String = "",
    val lastName: String = "",
    val fullName: String = "",
    val email: String = "",
    val password: String = "",
    val role: String = AppConstants.ROLE_STUDENT,
    val approvalStatus: String = AppConstants.APPROVAL_APPROVED,
    val createdAt: Timestamp? = null
) {
    val isAdmin: Boolean
        get() = role.equals(AppConstants.ROLE_ADMIN, ignoreCase = true)

    val isApproved: Boolean
        get() = isAdmin || approvalStatus.equals(AppConstants.APPROVAL_APPROVED, ignoreCase = true)

    val isPendingApproval: Boolean
        get() = !isAdmin && approvalStatus.equals(AppConstants.APPROVAL_PENDING, ignoreCase = true)

    val isRejected: Boolean
        get() = !isAdmin && approvalStatus.equals(AppConstants.APPROVAL_REJECTED, ignoreCase = true)

    fun getDisplayFirstName(): String {
        val fromFirstName = firstName.trim()
        if (fromFirstName.isNotEmpty()) return fromFirstName

        val fromFullName = fullName.trim().substringBefore(" ")
        if (fromFullName.isNotEmpty()) return fromFullName

        return "Student"
    }

    fun getDisplayFullName(): String {
        val combined = fullName.trim()
        if (combined.isNotEmpty()) return combined

        val fromParts = listOf(firstName, middleName, lastName)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        return fromParts.ifEmpty { email.ifEmpty { "Unknown User" } }
    }
}
