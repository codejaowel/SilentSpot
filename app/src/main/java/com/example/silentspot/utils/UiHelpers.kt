package com.example.silentspot.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Patterns
import android.view.View
import android.widget.EditText
import android.widget.Toast

fun View.setVisibleOrGone(isVisible: Boolean) {
    visibility = if (isVisible) View.VISIBLE else View.GONE
}

fun Context.showShortToast(message: String) {
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

fun Activity.openActivityAndClearBackstack(destination: Class<*>) {
    val intent = Intent(this, destination)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    startActivity(intent)
    finish()
}

fun EditText.getInputText(trim: Boolean = true): String {
    val rawText = text?.toString().orEmpty()
    return if (trim) rawText.trim() else rawText
}

fun String.isValidEmailFormat(): Boolean = Patterns.EMAIL_ADDRESS.matcher(this).matches()
