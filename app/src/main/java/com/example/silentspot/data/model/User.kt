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
    val createdAt: Timestamp? = null
) {
    val isAdmin: Boolean
        get() = role.equals(AppConstants.ROLE_ADMIN, ignoreCase = true)

    fun getDisplayFirstName(): String {
        val fromFirstName = firstName.trim()
        if (fromFirstName.isNotEmpty()) return fromFirstName

        val fromFullName = fullName.trim().substringBefore(" ")
        if (fromFullName.isNotEmpty()) return fromFullName

        return "Student"
    }
}
