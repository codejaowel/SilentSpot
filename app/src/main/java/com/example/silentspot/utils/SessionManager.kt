package com.example.silentspot.utils

import android.content.Context
import com.example.silentspot.data.model.User

/**
 * Persists and retrieves the currently signed-in user session using Android SharedPreferences.
 *
 * Preferences file name (`silentspot_user_session`) and keys are preserved so existing
 * signed-in users remain authenticated across app updates.
 */
class SessionManager(context: Context) {

    private val preferences = context.applicationContext.getSharedPreferences(
        Constants.PREFS_SESSION_NAME,
        Context.MODE_PRIVATE
    )

    /**
     * PURPOSE: Saves the signed-in user's profile locally so the app stays logged in across restarts.
     * INPUT: `user` object returned from AuthRepository sign-in, registration, or profile refresh.
     * PROCESS: Writes user ID, name fields, email, role, and `is_logged_in = true` into SharedPreferences.
     * OUTPUT: Persists session data asynchronously via `apply()`.
     * CALLS: SharedPreferences.Editor.
     */
    fun save(user: User) {
        preferences.edit()
            .putString(KEY_USER_UID, user.uid)
            .putString(KEY_FIRST_NAME, user.firstName)
            .putString(KEY_MIDDLE_NAME, user.middleName)
            .putString(KEY_LAST_NAME, user.lastName)
            .putString(KEY_FULL_NAME, user.fullName)
            .putString(KEY_EMAIL, user.email)
            .putString(KEY_ROLE, user.role)
            .putBoolean(KEY_IS_LOGGED_IN, true)
            .apply()
    }

    /**
     * PURPOSE: Reconstructs the cached User from SharedPreferences if a valid session exists.
     * INPUT: No parameters.
     * PROCESS: Checks `isLoggedIn()`, reads stored user fields, and defaults role to `ROLE_STUDENT` if empty.
     * OUTPUT: Cached `User` object, or null when no user is logged in.
     * CALLS: isLoggedIn(), getValue(), Constants.ROLE_STUDENT, and User model.
     */
    fun getUser(): User? {
        if (!isLoggedIn()) return null
        return User(
            uid = getValue(KEY_USER_UID),
            firstName = getValue(KEY_FIRST_NAME),
            middleName = getValue(KEY_MIDDLE_NAME),
            lastName = getValue(KEY_LAST_NAME),
            fullName = getValue(KEY_FULL_NAME),
            email = getValue(KEY_EMAIL),
            role = getValue(KEY_ROLE).ifEmpty { Constants.ROLE_STUDENT }
        )
    }

    /**
     * PURPOSE: Returns the Firestore document ID (`uid`) of the currently signed-in user.
     * INPUT: No parameters.
     * PROCESS: Reads `user_uid` from SharedPreferences.
     * OUTPUT: User ID string, or empty string if signed out.
     * CALLS: getValue().
     */
    fun userId(): String = getValue(KEY_USER_UID)

    /**
     * PURPOSE: Checks whether an active user session is stored locally.
     * INPUT: No parameters.
     * PROCESS: Verifies both the `is_logged_in` boolean flag and non-empty `user_uid`.
     * OUTPUT: True when a session is active; false otherwise.
     * CALLS: userId().
     */
    fun isLoggedIn(): Boolean =
        preferences.getBoolean(KEY_IS_LOGGED_IN, false) && userId().isNotEmpty()

    /**
     * PURPOSE: Clears all saved session fields when the user logs out.
     * INPUT: No parameters.
     * PROCESS: Removes all keys from the session SharedPreferences file.
     * OUTPUT: Local session cleared asynchronously via `apply()`.
     * CALLS: SharedPreferences.Editor.clear().
     */
    fun clear() {
        preferences.edit().clear().apply()
    }

    private fun getValue(key: String): String = preferences.getString(key, null).orEmpty()

    private companion object {
        const val KEY_USER_UID = "user_uid"
        const val KEY_FIRST_NAME = "first_name"
        const val KEY_MIDDLE_NAME = "middle_name"
        const val KEY_LAST_NAME = "last_name"
        const val KEY_FULL_NAME = "full_name"
        const val KEY_EMAIL = "email"
        const val KEY_ROLE = "role"
        const val KEY_IS_LOGGED_IN = "is_logged_in"
    }
}
