package com.example.silentspot.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Patterns
import android.view.View
import android.widget.EditText
import android.widget.Toast

/**
 * PURPOSE: Shows or hides a View using a boolean condition (`View.VISIBLE` vs `View.GONE`).
 * INPUT: `visible` boolean indicating whether the view should be visible.
 * PROCESS: Updates the receiver view's `visibility` property.
 * OUTPUT: Mutates the view's visibility state.
 * CALLS: android.view.View.
 */
fun View.visibleIf(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
}

/**
 * PURPOSE: Displays a short Android Toast notification from any Context.
 * INPUT: `message` string to show to the user.
 * PROCESS: Creates and displays a `Toast.LENGTH_SHORT` message.
 * OUTPUT: Shows toast on screen.
 * CALLS: android.widget.Toast.
 */
fun Context.toast(message: String) {
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

/**
 * PURPOSE: Opens a target Activity and clears the previous Activity backstack.
 * INPUT: `destination` Activity class to launch.
 * PROCESS: Starts `destination` with `NEW_TASK | CLEAR_TASK` flags and finishes the current Activity.
 * OUTPUT: Navigates cleanly to the target screen so the user cannot press Back into auth screens.
 * CALLS: Activity.startActivity() and Activity.finish().
 */
fun Activity.navigateTo(destination: Class<*>) {
    val intent = Intent(this, destination)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    startActivity(intent)
    finish()
}

/**
 * PURPOSE: Extracts text safely from an EditText without null-pointer risk.
 * INPUT: `trim` boolean (default true) controlling whether leading/trailing whitespace is removed.
 * PROCESS: Converts `EditText.text` to string, trims if requested, and returns empty string if null.
 * OUTPUT: Clean input string.
 * CALLS: EditText.getText().
 */
fun EditText.textOf(trim: Boolean = true): String {
    val rawText = text?.toString().orEmpty()
    return if (trim) rawText.trim() else rawText
}

/**
 * PURPOSE: Checks whether a string matches standard email address syntax.
 * INPUT: Receiver String email address.
 * PROCESS: Tests the string against Android's built-in `Patterns.EMAIL_ADDRESS` regex.
 * OUTPUT: True if valid email format; false otherwise.
 * CALLS: android.util.Patterns.EMAIL_ADDRESS.
 */
fun String.isValidEmail(): Boolean = Patterns.EMAIL_ADDRESS.matcher(this).matches()
