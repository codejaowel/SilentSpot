package com.example.silentspot.data.repository

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.silentspot.data.model.User
import com.example.silentspot.utils.AppConstants
import com.example.silentspot.utils.PasswordUtils
import com.example.silentspot.utils.SessionManager
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore

object AuthRepository {

    private const val TAG = "AuthRepository"
    private const val TIMEOUT_MESSAGE =
        "Connection timed out. Please check your internet connection and try again."

    private val mainHandler = Handler(Looper.getMainLooper())
    private val usersCollection
        get() = FirebaseFirestore.getInstance().collection(AppConstants.COLLECTION_USERS)

    // Session
    fun getSavedUserFromSession(context: Context): User? = SessionManager(context).getUserFromPrefs()

    fun hasActiveUserSession(context: Context): Boolean = SessionManager(context).isUserLoggedInPrefs()

    fun clearUserSession(context: Context) = SessionManager(context).clearUserPrefs()

    // Firebase sign in
    fun signInUserWithFirestore(
        context: Context,
        email: String,
        password: String,
        onSuccess: (User) -> Unit,
        onError: (String) -> Unit
    ) {
        val guard = RequestTimeoutGuard(onError)
        val normalizedEmail = email.trim()

        usersCollection.whereEqualTo(AppConstants.FIELD_EMAIL, normalizedEmail).get()
            .addOnSuccessListener { querySnapshot ->
                if (!guard.tryFinish()) return@addOnSuccessListener

                val matchedUser = querySnapshot.documents
                    .firstOrNull { document ->
                        val storedPassword = document.getString(AppConstants.FIELD_PASSWORD).orEmpty()
                        PasswordUtils.verifyPasswordMatchesStored(password, storedPassword)
                    }
                    ?.let { document ->
                        document.toObject(User::class.java)?.copy(uid = document.id)
                    }

                if (matchedUser == null) {
                    onError("Invalid email or password. Please try again.")
                } else {
                    SessionManager(context).saveUserToPrefs(matchedUser)
                    onSuccess(matchedUser)
                }
            }
            .addOnFailureListener { exception ->
                if (!guard.tryFinish()) return@addOnFailureListener
                onError(buildAuthErrorMessage(exception))
            }
    }

    // Firebase register
    fun registerUserInFirestore(
        context: Context,
        firstName: String,
        middleName: String,
        lastName: String,
        email: String,
        password: String,
        role: String = determineRoleFromEmail(email),
        onSuccess: (User) -> Unit,
        onError: (String) -> Unit
    ) {
        val guard = RequestTimeoutGuard(onError)
        val normalizedEmail = email.trim()

        usersCollection.whereEqualTo(AppConstants.FIELD_EMAIL, normalizedEmail).get()
            .addOnSuccessListener { existingUsers ->
                if (guard.isFinished) return@addOnSuccessListener

                if (!existingUsers.isEmpty) {
                    if (guard.tryFinish()) {
                        onError("This email address is already registered.")
                    }
                    return@addOnSuccessListener
                }

                saveNewUserToFirestore(
                    context = context,
                    guard = guard,
                    firstName = firstName.trim(),
                    middleName = middleName.trim(),
                    lastName = lastName.trim(),
                    email = normalizedEmail,
                    password = password,
                    role = role,
                    onSuccess = onSuccess,
                    onError = onError
                )
            }
            .addOnFailureListener { exception ->
                if (!guard.tryFinish()) return@addOnFailureListener
                onError(buildAuthErrorMessage(exception))
            }
    }

    private fun saveNewUserToFirestore(
        context: Context,
        guard: RequestTimeoutGuard,
        firstName: String,
        middleName: String,
        lastName: String,
        email: String,
        password: String,
        role: String,
        onSuccess: (User) -> Unit,
        onError: (String) -> Unit
    ) {
        val documentRef = usersCollection.document()
        val combinedFullName = listOf(firstName, middleName, lastName)
            .filter { it.isNotBlank() }
            .joinToString(" ")

        val newUser = User(
            uid = documentRef.id,
            firstName = firstName,
            middleName = middleName,
            lastName = lastName,
            fullName = combinedFullName,
            email = email,
            password = PasswordUtils.hashPasswordToSha256(password),
            role = role,
            createdAt = Timestamp.now()
        )

        documentRef.set(newUser)
            .addOnSuccessListener {
                if (!guard.tryFinish()) return@addOnSuccessListener
                SessionManager(context).saveUserToPrefs(newUser)
                onSuccess(newUser)
            }
            .addOnFailureListener { exception ->
                if (!guard.tryFinish()) return@addOnFailureListener
                onError(buildAuthErrorMessage(exception))
            }
    }

    // Firebase profile
    fun refreshUserProfileFromFirestore(context: Context, onResult: (User?) -> Unit) {
        val session = SessionManager(context)
        val cachedUser = session.getUserFromPrefs() ?: return onResult(null)

        usersCollection.document(cachedUser.uid).get()
            .addOnSuccessListener { document ->
                val freshUser = document.toObject(User::class.java)?.copy(uid = document.id)
                if (freshUser != null) {
                    session.saveUserToPrefs(freshUser)
                    onResult(freshUser)
                } else {
                    onResult(cachedUser)
                }
            }
            .addOnFailureListener { exception ->
                Log.w(TAG, "Profile refresh failed; using cached session", exception)
                onResult(cachedUser)
            }
    }

    private fun determineRoleFromEmail(email: String): String =
        if (email.contains(AppConstants.ROLE_ADMIN, ignoreCase = true)) {
            AppConstants.ROLE_ADMIN
        } else {
            AppConstants.ROLE_STUDENT
        }

    private fun buildAuthErrorMessage(exception: Exception): String {
        Log.e(TAG, "Firestore authentication error", exception)
        val rawMessage = exception.message.orEmpty()
        return when {
            rawMessage.contains("PERMISSION_DENIED", ignoreCase = true) ->
                "Firestore Permission Denied: Please update Security Rules in Firebase Console."
            rawMessage.contains("UNAVAILABLE", ignoreCase = true) ->
                "Firestore Unavailable: Please check your internet connection."
            rawMessage.contains("NOT_FOUND", ignoreCase = true) ->
                "Firestore Database not found: Please verify Firebase project setup."
            else -> exception.localizedMessage ?: "Database connection error."
        }
    }

    private class RequestTimeoutGuard(onTimeout: (String) -> Unit) {
        var isFinished: Boolean = false
            private set

        private val timeoutRunnable = Runnable {
            if (!isFinished) {
                isFinished = true
                onTimeout(TIMEOUT_MESSAGE)
            }
        }

        init {
            mainHandler.postDelayed(timeoutRunnable, AppConstants.NETWORK_TIMEOUT_MS)
        }

        fun tryFinish(): Boolean {
            if (isFinished) return false
            isFinished = true
            mainHandler.removeCallbacks(timeoutRunnable)
            return true
        }
    }
}
