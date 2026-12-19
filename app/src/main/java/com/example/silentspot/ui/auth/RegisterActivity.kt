package com.example.silentspot.ui.auth

import android.os.Bundle
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import com.example.silentspot.R
import com.example.silentspot.data.repository.AuthRepository
import com.example.silentspot.databinding.ActivityRegisterBinding
import com.example.silentspot.ui.dashboard.DashboardActivity
import com.example.silentspot.utils.AppConstants
import com.example.silentspot.utils.getInputText
import com.example.silentspot.utils.isValidEmailFormat
import com.example.silentspot.utils.openActivityAndClearBackstack
import com.example.silentspot.utils.setVisibleOrGone
import com.example.silentspot.utils.showShortToast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class RegisterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRegisterBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRegisterBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnRegister.setOnClickListener { validateAndRegisterUser() }

        binding.etRegisterConfirmPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                validateAndRegisterUser()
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

    private fun validateAndRegisterUser() = with(binding) {
        val firstName = etRegisterFirstName.getInputText()
        val middleName = etRegisterMiddleName.getInputText()
        val lastName = etRegisterLastName.getInputText()
        val email = etRegisterEmail.getInputText()
        val password = etRegisterPassword.getInputText(trim = false)
        val confirmPassword = etRegisterConfirmPassword.getInputText(trim = false)
        val requiredError = getString(R.string.error_field_required)

        tilRegisterFirstName.error = if (firstName.isEmpty()) requiredError else null
        tilRegisterLastName.error = if (lastName.isEmpty()) requiredError else null
        tilRegisterEmail.error = when {
            email.isEmpty() -> requiredError
            !email.isValidEmailFormat() -> getString(R.string.error_invalid_email)
            else -> null
        }
        tilRegisterPassword.error = when {
            password.isEmpty() -> requiredError
            password.length < AppConstants.MIN_PASSWORD_LENGTH -> getString(R.string.error_password_too_short)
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

        showRegisterLoadingState(true)
        AuthRepository.registerUserInFirestore(
            context = this@RegisterActivity,
            firstName = firstName,
            middleName = middleName,
            lastName = lastName,
            email = email,
            password = password,
            onSuccess = { createdUser ->
                if (isFinishing || isDestroyed) return@registerUserInFirestore
                if (createdUser.isApproved) {
                    showShortToast(getString(R.string.msg_register_success))
                    openActivityAndClearBackstack(DashboardActivity::class.java)
                } else {
                    showRegisterLoadingState(false)
                    MaterialAlertDialogBuilder(this@RegisterActivity)
                        .setTitle(R.string.title_registration_pending)
                        .setMessage(R.string.msg_registration_pending)
                        .setCancelable(false)
                        .setPositiveButton("OK") { _, _ -> finish() }
                        .show()
                }
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@registerUserInFirestore
                showRegisterLoadingState(false)
                tilRegisterEmail.error = errorMessage
            }
        )
    }

    private fun showRegisterLoadingState(isLoading: Boolean) = with(binding) {
        layoutRegisterLoading.setVisibleOrGone(isLoading)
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
