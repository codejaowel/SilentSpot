package com.example.silentspot.utils

import java.security.MessageDigest

/**
 * Provides SHA-256 password hashing and credential verification utilities
 * for SilentSpot's custom Firestore `users` authentication.
 */
object PasswordUtils {

    /**
     * PURPOSE: Hashes a plain-text password using SHA-256 before storing or comparing in Firestore.
     * INPUT: `rawPassword` plain-text string entered by the user.
     * PROCESS: Computes the SHA-256 digest of the UTF-8 bytes and formats each byte as two lowercase hex digits.
     * OUTPUT: 64-character lowercase hexadecimal SHA-256 string.
     * CALLS: java.security.MessageDigest.
     */
    fun hash(rawPassword: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(rawPassword.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * PURPOSE: Verifies a login password against the stored password value in Firestore.
     * INPUT: `rawPassword` entered by the user, and `storedPassword` saved on the Firestore user document.
     * PROCESS: Checks both are non-empty, then compares `hash(rawPassword)` (case-insensitive) or legacy plain-text match.
     * OUTPUT: True if credentials match; false otherwise.
     * CALLS: hash().
     */
    fun verify(rawPassword: String, storedPassword: String): Boolean =
        rawPassword.isNotEmpty() && storedPassword.isNotEmpty() &&
            (hash(rawPassword).equals(storedPassword, ignoreCase = true) || rawPassword == storedPassword)
}
