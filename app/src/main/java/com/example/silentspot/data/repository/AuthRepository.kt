package com.example.silentspot.data.repository

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.silentspot.data.model.User
import com.example.silentspot.utils.Constants
import com.example.silentspot.utils.PasswordUtils
import com.example.silentspot.utils.SessionManager
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Handles user sign-in, registration, profile synchronization, and sign-out
 * against the Firestore `users` collection and local `SessionManager`.
 */
object AuthRepository {

    private const val TAG = "AuthRepository"
    private const val TIMEOUT_MESSAGE =
        "Connection timed out. Please check your internet connection and try again."

    private val mainHandler = Handler(Looper.getMainLooper())
    private val usersCollection
        get() = FirebaseFirestore.getInstance().collection(Constants.COLLECTION_USERS)

    /**
     * PURPOSE: Retrieves the currently signed-in User from local session storage.
     * INPUT: Android `context`.
     * PROCESS: Delegates to `SessionManager(context).getUser()`.
     * OUTPUT: Cached `User` object, or null if not logged in.
     * CALLS: SessionManager.getUser().
     */
    fun currentUser(context: Context): User? = SessionManager(context).getUser()

    /**
     * PURPOSE: Checks whether a user is currently authenticated on this device.
     * INPUT: Android `context`.
     * PROCESS: Delegates to `SessionManager(context).isLoggedIn()`.
     * OUTPUT: True if a valid local session exists; false otherwise.
     * CALLS: SessionManager.isLoggedIn().
     */
    fun isLoggedIn(context: Context): Boolean = SessionManager(context).isLoggedIn()

    /**
     * PURPOSE: Signs the current user out by wiping local session data.
     * INPUT: Android `context`.
     * PROCESS: Clears `SessionManager` SharedPreferences.
     * OUTPUT: Local session cleared.
     * CALLS: SessionManager.clear().
     */
    fun signOut(context: Context) = SessionManager(context).clear()

    /**
     * PURPOSE: Authenticates a user using email and password against Firestore `users`.
     * INPUT: `context`, `email`, `password`, `onSuccess(User)`, and `onError(String)`.
     * PROCESS: Starts a 12-second timeout guard, queries `users` by `email`, verifies the password hash with `PasswordUtils`, saves the session, and notifies the caller.
     * OUTPUT: Invokes `onSuccess(user)` or `onError(message)` on the main thread.
     * CALLS: Firestore `users` query, PasswordUtils.verify(), SessionManager.save().
     */
    fun signIn(
        context: Context,
        email: String,
        password: String,
        onSuccess: (User) -> Unit,
        onError: (String) -> Unit
    ) {
        val guard = RequestTimeoutGuard(onError)
        val normalizedEmail = email.trim()

        usersCollection.whereEqualTo(Constants.FIELD_EMAIL, normalizedEmail).get()
            .addOnSuccessListener { querySnapshot ->
                if (!guard.tryFinish()) return@addOnSuccessListener

                val matchedUser = querySnapshot.documents
                    .firstOrNull { document ->
                        val storedPassword = document.getString(Constants.FIELD_PASSWORD).orEmpty()
                        PasswordUtils.verify(password, storedPassword)
                    }
                    ?.let { document ->
                        document.toObject(User::class.java)?.copy(uid = document.id)
                    }

                if (matchedUser == null) {
                    onError("Invalid email or password. Please try again.")
                } else {
                    SessionManager(context).save(matchedUser)
                    onSuccess(matchedUser)
                }
            }
            .addOnFailureListener { exception ->
                if (!guard.tryFinish()) return@addOnFailureListener
                onError(formatErrorMessage(exception))
            }
    }

    /**
     * PURPOSE: Registers a new student or administrator account in Firestore.
     * INPUT: `context`, name fields, `email`, `password`, `role` (auto-assigns admin if email contains "admin"), `onSuccess(User)`, and `onError(String)`.
     * PROCESS: Checks Firestore for an existing account with the same email, hashes the password via `PasswordUtils`, writes the new User document, saves the session, and triggers `onSuccess`.
     * OUTPUT: Invokes `onSuccess(user)` or `onError(message)`.
     * CALLS: Firestore `users` query/write, createUserDocument(), PasswordUtils.hash(), SessionManager.save().
     */
    fun register(
        context: Context,
        firstName: String,
        middleName: String,
        lastName: String,
        email: String,
        password: String,
        role: String = defaultRoleForEmail(email),
        onSuccess: (User) -> Unit,
        onError: (String) -> Unit
    ) {
        val guard = RequestTimeoutGuard(onError)
        val normalizedEmail = email.trim()

        usersCollection.whereEqualTo(Constants.FIELD_EMAIL, normalizedEmail).get()
            .addOnSuccessListener { existingUsers ->
                if (guard.isFinished) return@addOnSuccessListener

                if (!existingUsers.isEmpty) {
                    if (guard.tryFinish()) {
                        onError("This email address is already registered.")
                    }
                    return@addOnSuccessListener
                }

                createUserDocument(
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
                onError(formatErrorMessage(exception))
            }
    }

    private fun createUserDocument(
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
            password = PasswordUtils.hash(password),
            role = role,
            createdAt = Timestamp.now()
        )

        documentRef.set(newUser)
            .addOnSuccessListener {
                if (!guard.tryFinish()) return@addOnSuccessListener
                SessionManager(context).save(newUser)
                onSuccess(newUser)
            }
            .addOnFailureListener { exception ->
                if (!guard.tryFinish()) return@addOnFailureListener
                onError(formatErrorMessage(exception))
            }
    }

    /**
     * PURPOSE: Refreshes the signed-in user's profile from Firestore, falling back to local cache offline.
     * INPUT: `context` and `onResult(User?)` callback.
     * PROCESS: Loads cached user from `SessionManager`, fetches latest Firestore user doc by `uid`, updates cache if available, and returns the fresh or cached User.
     * OUTPUT: Calls `onResult` with the latest available User or null.
     * CALLS: SessionManager and Firestore `users/{uid}`.
     */
    fun fetchProfile(context: Context, onResult: (User?) -> Unit) {
        val session = SessionManager(context)
        val cachedUser = session.getUser() ?: return onResult(null)

        usersCollection.document(cachedUser.uid).get()
            .addOnSuccessListener { document ->
                val freshUser = document.toObject(User::class.java)?.copy(uid = document.id)
                if (freshUser != null) {
                    session.save(freshUser)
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

    private fun defaultRoleForEmail(email: String): String =
        if (email.contains(Constants.ROLE_ADMIN, ignoreCase = true)) {
            Constants.ROLE_ADMIN
        } else {
            Constants.ROLE_STUDENT
        }

    private fun formatErrorMessage(exception: Exception): String {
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

    /** Prevents duplicate callbacks when a Firestore network call exceeds `NETWORK_TIMEOUT_MS`. */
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
            mainHandler.postDelayed(timeoutRunnable, Constants.NETWORK_TIMEOUT_MS)
        }

        fun tryFinish(): Boolean {
            if (isFinished) return false
            isFinished = true
            mainHandler.removeCallbacks(timeoutRunnable)
            return true
        }
    }
}
