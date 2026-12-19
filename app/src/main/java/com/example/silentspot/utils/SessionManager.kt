package com.example.silentspot.utils

import android.content.Context
import com.example.silentspot.data.model.User

class SessionManager(context: Context) {

    private val preferences = context.applicationContext.getSharedPreferences(
        AppConstants.PREFS_SESSION_NAME,
        Context.MODE_PRIVATE
    )

    fun saveUserToPrefs(user: User) {
        preferences.edit()
            .putString(KEY_USER_UID, user.uid)
            .putString(KEY_FIRST_NAME, user.firstName)
            .putString(KEY_MIDDLE_NAME, user.middleName)
            .putString(KEY_LAST_NAME, user.lastName)
            .putString(KEY_FULL_NAME, user.fullName)
            .putString(KEY_EMAIL, user.email)
            .putString(KEY_ROLE, user.role)
            .putString(KEY_APPROVAL_STATUS, user.approvalStatus)
            .putBoolean(KEY_IS_LOGGED_IN, true)
            .apply()
    }

    fun getUserFromPrefs(): User? {
        if (!isUserLoggedInPrefs()) return null
        return User(
            uid = readStringFromPrefs(KEY_USER_UID),
            firstName = readStringFromPrefs(KEY_FIRST_NAME),
            middleName = readStringFromPrefs(KEY_MIDDLE_NAME),
            lastName = readStringFromPrefs(KEY_LAST_NAME),
            fullName = readStringFromPrefs(KEY_FULL_NAME),
            email = readStringFromPrefs(KEY_EMAIL),
            role = readStringFromPrefs(KEY_ROLE).ifEmpty { AppConstants.ROLE_STUDENT },
            approvalStatus = readStringFromPrefs(KEY_APPROVAL_STATUS).ifEmpty { AppConstants.APPROVAL_APPROVED }
        )
    }

    fun getUserIdFromPrefs(): String = readStringFromPrefs(KEY_USER_UID)

    fun isUserLoggedInPrefs(): Boolean =
        preferences.getBoolean(KEY_IS_LOGGED_IN, false) && getUserIdFromPrefs().isNotEmpty()

    fun clearUserPrefs() {
        preferences.edit().clear().apply()
    }

    private fun readStringFromPrefs(key: String): String = preferences.getString(key, null).orEmpty()

    private companion object {
        const val KEY_USER_UID = "user_uid"
        const val KEY_FIRST_NAME = "first_name"
        const val KEY_MIDDLE_NAME = "middle_name"
        const val KEY_LAST_NAME = "last_name"
        const val KEY_FULL_NAME = "full_name"
        const val KEY_EMAIL = "email"
        const val KEY_ROLE = "role"
        const val KEY_APPROVAL_STATUS = "approval_status"
        const val KEY_IS_LOGGED_IN = "is_logged_in"
    }
}
