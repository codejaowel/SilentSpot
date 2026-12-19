package com.example.silentspot.utils

import java.security.MessageDigest

object PasswordUtils {

    fun hashPasswordToSha256(rawPassword: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(rawPassword.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun verifyPasswordMatchesStored(rawPassword: String, storedPassword: String): Boolean =
        rawPassword.isNotEmpty() && storedPassword.isNotEmpty() &&
            (hashPasswordToSha256(rawPassword).equals(storedPassword, ignoreCase = true) || rawPassword == storedPassword)
}
