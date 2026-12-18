package com.example.silentspot.utils

import java.security.MessageDigest

object PasswordUtils {

    fun hash(rawPassword: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(rawPassword.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun verify(rawPassword: String, storedPassword: String): Boolean =
        rawPassword.isNotEmpty() && storedPassword.isNotEmpty() &&
            (hash(rawPassword).equals(storedPassword, ignoreCase = true) || rawPassword == storedPassword)
}
