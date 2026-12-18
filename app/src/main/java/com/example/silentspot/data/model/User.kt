package com.example.silentspot.data.model

import com.example.silentspot.utils.Constants
import com.google.firebase.Timestamp

/**
 * Represents a registered SilentSpot user stored in the Firestore `users` collection.
 *
 * A user has either the `student` role (view-only dashboard) or `admin` role
 * (full dashboard, study-space CRUD, and ESP32 hardware diagnostics).
 */
data class User(
    val uid: String = "",
    val firstName: String = "",
    val middleName: String = "",
    val lastName: String = "",
    val fullName: String = "",
    val email: String = "",
    val password: String = "",
    val role: String = Constants.ROLE_STUDENT,
    val createdAt: Timestamp? = null
) {
    /**
     * PURPOSE: Checks whether this user holds administrator privileges.
     * INPUT: Uses the user's `role` string.
     * PROCESS: Compares `role` case-insensitively with `Constants.ROLE_ADMIN`.
     * OUTPUT: True if the user is an administrator; false otherwise.
     * CALLS: Constants.ROLE_ADMIN.
     */
    val isAdmin: Boolean
        get() = role.equals(Constants.ROLE_ADMIN, ignoreCase = true)

    /**
     * PURPOSE: Resolves a friendly first name to display on the dashboard header.
     * INPUT: Uses `firstName` and `fullName` on this User object.
     * PROCESS: Uses `firstName` if non-blank, otherwise extracts the first word of `fullName`, falling back to "Student".
     * OUTPUT: Non-blank display name string.
     * CALLS: Kotlin standard library String helpers.
     */
    fun displayFirstName(): String {
        val fromFirstName = firstName.trim()
        if (fromFirstName.isNotEmpty()) return fromFirstName

        val fromFullName = fullName.trim().substringBefore(" ")
        if (fromFullName.isNotEmpty()) return fromFullName

        return "Student"
    }
}
