package com.example.silentspot.ui.admin

import android.os.Bundle
import android.view.LayoutInflater
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.silentspot.R
import com.example.silentspot.data.model.User
import com.example.silentspot.data.repository.AuthRepository
import com.example.silentspot.databinding.ActivityUserManagementBinding
import com.example.silentspot.databinding.ItemUserAccountBinding
import com.example.silentspot.utils.AppConstants
import com.example.silentspot.utils.setVisibleOrGone
import com.example.silentspot.utils.showShortToast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.firebase.firestore.ListenerRegistration

class UserManagementActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUserManagementBinding
    private var usersListener: ListenerRegistration? = null
    private var allUsers: List<User> = emptyList()
    private var activeFilter: String = FILTER_ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val currentUser = AuthRepository.getSavedUserFromSession(this)
        if (currentUser?.isAdmin != true) {
            showShortToast("Administrator privileges required.")
            finish()
            return
        }

        binding = ActivityUserManagementBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnUserManagementBack.setOnClickListener { finish() }
        binding.swipeRefreshUsers.setColorSchemeResources(R.color.colorPrimary)
        binding.swipeRefreshUsers.setOnRefreshListener { subscribeToUsersFromFirestore() }

        binding.chipGroupUserFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            activeFilter = when (checkedIds.firstOrNull()) {
                R.id.chipFilterPending -> FILTER_PENDING
                R.id.chipFilterApproved -> FILTER_APPROVED
                else -> FILTER_ALL
            }
            renderFilteredUsers()
        }

        subscribeToUsersFromFirestore()
    }

    // Firestore user list
    private fun subscribeToUsersFromFirestore() {
        binding.layoutUsersLoading.setVisibleOrGone(allUsers.isEmpty())
        binding.layoutUsersEmpty.setVisibleOrGone(false)

        usersListener?.remove()
        usersListener = AuthRepository.observeUsersFromFirestore(
            onUpdate = { users ->
                if (isFinishing || isDestroyed) return@observeUsersFromFirestore
                allUsers = users
                binding.swipeRefreshUsers.isRefreshing = false
                binding.layoutUsersLoading.setVisibleOrGone(false)
                updateSummaryCounters(users)
                renderFilteredUsers()
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@observeUsersFromFirestore
                binding.swipeRefreshUsers.isRefreshing = false
                binding.layoutUsersLoading.setVisibleOrGone(false)
                Snackbar.make(binding.root, errorMessage, Snackbar.LENGTH_LONG).show()
            }
        )
    }

    private fun updateSummaryCounters(users: List<User>) {
        val pendingCount = users.count { it.isPendingApproval }
        val approvedCount = users.count { it.isApproved }
        binding.tvPendingUsersCount.text = pendingCount.toString()
        binding.tvApprovedUsersCount.text = approvedCount.toString()
    }

    private fun renderFilteredUsers() {
        val filteredUsers = when (activeFilter) {
            FILTER_PENDING -> allUsers.filter { it.isPendingApproval }
            FILTER_APPROVED -> allUsers.filter { it.isApproved }
            else -> allUsers
        }

        binding.layoutUsersContainer.removeAllViews()
        binding.layoutUsersEmpty.setVisibleOrGone(filteredUsers.isEmpty())
        if (filteredUsers.isEmpty()) return

        val inflater = LayoutInflater.from(this)
        for (user in filteredUsers) {
            val itemBinding = ItemUserAccountBinding.inflate(inflater, binding.layoutUsersContainer, false)
            bindUserAccountCard(itemBinding, user)
            binding.layoutUsersContainer.addView(itemBinding.root)
        }
    }

    // Card binding & actions
    private fun bindUserAccountCard(itemBinding: ItemUserAccountBinding, user: User) = with(itemBinding) {
        tvUserFullName.text = user.getDisplayFullName()
        tvUserEmail.text = user.email
        tvUserRoleLabel.text = user.role.uppercase()

        when {
            user.isAdmin -> {
                tvUserStatusBadge.text = "ADMIN"
                tvUserStatusBadge.setBackgroundResource(R.drawable.bg_db_badge)
                tvUserStatusBadge.setTextColor(ContextCompat.getColor(this@UserManagementActivity, R.color.colorPrimary))
                layoutUserActions.setVisibleOrGone(false)
            }
            user.isPendingApproval -> {
                tvUserStatusBadge.text = AppConstants.APPROVAL_PENDING
                tvUserStatusBadge.setBackgroundResource(R.drawable.bg_status_moderate)
                tvUserStatusBadge.setTextColor(ContextCompat.getColor(this@UserManagementActivity, R.color.colorModerate))
                layoutUserActions.setVisibleOrGone(true)
                btnApproveUser.setVisibleOrGone(true)
                btnDeclineUser.setVisibleOrGone(true)
                btnDeclineUser.text = "Decline"
                btnDeleteUser.setVisibleOrGone(false)
                btnApproveUser.setOnClickListener { updateUserStatus(user, AppConstants.APPROVAL_APPROVED, "Approved ${user.getDisplayFirstName()}.") }
                btnDeclineUser.setOnClickListener { confirmDeclineOrRevokeUser(user, isRevoke = false) }
            }
            user.isApproved -> {
                tvUserStatusBadge.text = AppConstants.APPROVAL_APPROVED
                tvUserStatusBadge.setBackgroundResource(R.drawable.bg_status_quiet)
                tvUserStatusBadge.setTextColor(ContextCompat.getColor(this@UserManagementActivity, R.color.colorQuiet))
                layoutUserActions.setVisibleOrGone(true)
                btnApproveUser.setVisibleOrGone(false)
                btnDeclineUser.setVisibleOrGone(true)
                btnDeclineUser.text = "Revoke"
                btnDeleteUser.setVisibleOrGone(false)
                btnDeclineUser.setOnClickListener { confirmDeclineOrRevokeUser(user, isRevoke = true) }
            }
            else -> {
                tvUserStatusBadge.text = AppConstants.APPROVAL_REJECTED
                tvUserStatusBadge.setBackgroundResource(R.drawable.bg_status_noisy)
                tvUserStatusBadge.setTextColor(ContextCompat.getColor(this@UserManagementActivity, R.color.colorNoisy))
                layoutUserActions.setVisibleOrGone(true)
                btnApproveUser.setVisibleOrGone(true)
                btnDeclineUser.setVisibleOrGone(false)
                btnDeleteUser.setVisibleOrGone(true)
                btnApproveUser.setOnClickListener { updateUserStatus(user, AppConstants.APPROVAL_APPROVED, "Approved ${user.getDisplayFirstName()}.") }
                btnDeleteUser.setOnClickListener { confirmDeleteUserAccount(user) }
            }
        }
    }

    private fun updateUserStatus(user: User, newStatus: String, successMessage: String) {
        AuthRepository.updateUserApprovalStatusInFirestore(
            userId = user.uid,
            approvalStatus = newStatus,
            onSuccess = {
                if (isFinishing || isDestroyed) return@updateUserApprovalStatusInFirestore
                showShortToast(successMessage)
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@updateUserApprovalStatusInFirestore
                Snackbar.make(binding.root, errorMessage, Snackbar.LENGTH_LONG).show()
            }
        )
    }

    private fun confirmDeclineOrRevokeUser(user: User, isRevoke: Boolean) {
        val actionLabel = if (isRevoke) "Revoke Access" else "Decline Registration"
        val message = if (isRevoke) {
            "Revoke sign-in access for '${user.getDisplayFullName()}' (${user.email})?"
        } else {
            "Decline the registration request from '${user.getDisplayFullName()}' (${user.email})?"
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(actionLabel)
            .setMessage(message)
            .setPositiveButton(if (isRevoke) "Revoke" else "Decline") { _, _ ->
                updateUserStatus(
                    user = user,
                    newStatus = AppConstants.APPROVAL_REJECTED,
                    successMessage = if (isRevoke) "Revoked access for ${user.getDisplayFirstName()}." else "Declined ${user.getDisplayFirstName()}."
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDeleteUserAccount(user: User) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete User Account?")
            .setMessage("Permanently remove '${user.getDisplayFullName()}' (${user.email}) from Firestore?")
            .setPositiveButton("Delete") { _, _ ->
                AuthRepository.deleteUserFromFirestore(
                    userId = user.uid,
                    onSuccess = {
                        if (isFinishing || isDestroyed) return@deleteUserFromFirestore
                        showShortToast("Deleted account for ${user.getDisplayFirstName()}.")
                    },
                    onError = { errorMessage ->
                        if (isFinishing || isDestroyed) return@deleteUserFromFirestore
                        Snackbar.make(binding.root, errorMessage, Snackbar.LENGTH_LONG).show()
                    }
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroy() {
        usersListener?.remove()
        super.onDestroy()
    }

    private companion object {
        const val FILTER_ALL = "ALL"
        const val FILTER_PENDING = "PENDING"
        const val FILTER_APPROVED = "APPROVED"
    }
}
