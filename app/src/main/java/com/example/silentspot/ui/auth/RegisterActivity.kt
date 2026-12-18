package com.example.silentspot.ui.auth

import android.os.Bundle
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import com.example.silentspot.R
import com.example.silentspot.data.repository.AuthRepository
import com.example.silentspot.databinding.ActivityRegisterBinding
import com.example.silentspot.ui.dashboard.DashboardActivity
import com.example.silentspot.utils.Constants
import com.example.silentspot.utils.isValidEmail
import com.example.silentspot.utils.navigateTo
import com.example.silentspot.utils.textOf
import com.example.silentspot.utils.toast
import com.example.silentspot.utils.visibleIf

/**
 * Handles new student and administrator account registration.
 *
 * Execution Flow:
 * 1. Validates required name fields, email syntax, password length (>= 6), and confirmation match.
 * 2. Calls `AuthRepository.register()` to check duplicate email and create the Firestore user document.
 * 3. Accounts with "admin" in the email automatically receive the `admin` role; others receive `student`.
 * 4. Saves the session via `SessionManager` and navigates directly to `DashboardActivity`.
 */
class RegisterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRegisterBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRegisterBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnRegister.setOnClickListener { attemptRegister() }

        binding.etRegisterConfirmPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptRegister()
                true
            } else {
                false
            }
        }

        binding.tvRegisterLoginLink.setOnClickListener {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.slide_out_right)
        }
    }

    /**
     * PURPOSE: Validates registration form inputs and creates a new user account in Firestore.
     * INPUT: Reads first/middle/last name, email, password, and confirm-password fields from ViewBinding.
     * PROCESS: Validates all inputs, enables the loading scrim, and delegates creation to `AuthRepository.register()`.
     * OUTPUT: Shows success toast and opens `DashboardActivity`, or displays an inline email error on failure.
     * CALLS: AuthRepository.register(), String.isValidEmail(), setLoading(), and Activity.navigateTo().
     */
    private fun attemptRegister() = with(binding) {
        val firstName = etRegisterFirstName.textOf()
        val middleName = etRegisterMiddleName.textOf()
        val lastName = etRegisterLastName.textOf()
        val email = etRegisterEmail.textOf()
        val password = etRegisterPassword.textOf(trim = false)
        val confirmPassword = etRegisterConfirmPassword.textOf(trim = false)
        val requiredError = getString(R.string.error_field_required)

        tilRegisterFirstName.error = if (firstName.isEmpty()) requiredError else null
        tilRegisterLastName.error = if (lastName.isEmpty()) requiredError else null
        tilRegisterEmail.error = when {
            email.isEmpty() -> requiredError
            !email.isValidEmail() -> getString(R.string.error_invalid_email)
            else -> null
        }
        tilRegisterPassword.error = when {
            password.isEmpty() -> requiredError
            password.length < Constants.MIN_PASSWORD_LENGTH -> getString(R.string.error_password_too_short)
            else -> null
        }
        tilRegisterConfirmPassword.error = when {
            confirmPassword.isEmpty() -> requiredError
            confirmPassword != password -> getString(R.string.error_passwords_no_match)
            else -> null
        }

        val inputLayouts = listOf(
            tilRegisterFirstName,
            tilRegisterLastName,
            tilRegisterEmail,
            tilRegisterPassword,
            tilRegisterConfirmPassword
        )
        if (inputLayouts.any { it.error != null }) return@with

        setLoading(true)
        AuthRepository.register(
            context = this@RegisterActivity,
            firstName = firstName,
            middleName = middleName,
            lastName = lastName,
            email = email,
            password = password,
            onSuccess = {
                if (isFinishing || isDestroyed) return@register
                toast(getString(R.string.msg_register_success))
                navigateTo(DashboardActivity::class.java)
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@register
                setLoading(false)
                tilRegisterEmail.error = errorMessage
            }
        )
    }

    private fun setLoading(isLoading: Boolean) = with(binding) {
        layoutRegisterLoading.visibleIf(isLoading)
        listOf(
            btnRegister,
            etRegisterFirstName,
            etRegisterMiddleName,
            etRegisterLastName,
            etRegisterEmail,
            etRegisterPassword,
            etRegisterConfirmPassword
        ).forEach { it.isEnabled = !isLoading }
    }
}
