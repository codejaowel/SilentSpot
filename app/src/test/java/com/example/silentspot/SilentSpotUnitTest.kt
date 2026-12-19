package com.example.silentspot

import com.example.silentspot.data.model.DeviceLog
import com.example.silentspot.data.model.StudySpace
import com.example.silentspot.data.model.User
import com.example.silentspot.utils.AppConstants
import com.example.silentspot.utils.NoiseLevelUtils
import com.example.silentspot.utils.PasswordUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SilentSpotUnitTest {

    @Test
    fun testPasswordHashingAndVerification() {
        val rawPassword = "StudentPassword2026"
        val hash = PasswordUtils.hashPasswordToSha256(rawPassword)

        assertTrue(hash.isNotEmpty())
        assertEquals(64, hash.length)

        assertTrue(PasswordUtils.verifyPasswordMatchesStored(rawPassword, hash))
        assertFalse(PasswordUtils.verifyPasswordMatchesStored("WrongPassword", hash))
        assertTrue(PasswordUtils.verifyPasswordMatchesStored("plainText123", "plainText123"))
    }

    @Test
    fun testNoiseLevelClassification() {
        assertEquals(AppConstants.STATUS_QUIET, NoiseLevelUtils.getNoiseStatusLabel(25.0))
        assertEquals(AppConstants.STATUS_QUIET, NoiseLevelUtils.getNoiseStatusLabel(55.0))
        assertEquals(AppConstants.STATUS_QUIET, NoiseLevelUtils.getNoiseStatusLabel(60.0))

        assertEquals(AppConstants.STATUS_MODERATE, NoiseLevelUtils.getNoiseStatusLabel(60.1))
        assertEquals(AppConstants.STATUS_MODERATE, NoiseLevelUtils.getNoiseStatusLabel(65.0))
        assertEquals(AppConstants.STATUS_MODERATE, NoiseLevelUtils.getNoiseStatusLabel(69.9))

        assertEquals(AppConstants.STATUS_NOISY, NoiseLevelUtils.getNoiseStatusLabel(70.0))
        assertEquals(AppConstants.STATUS_NOISY, NoiseLevelUtils.getNoiseStatusLabel(70.1))
        assertEquals(AppConstants.STATUS_NOISY, NoiseLevelUtils.getNoiseStatusLabel(85.0))
    }

    @Test
    fun testFindQuietestStudySpace() {
        val spaces = listOf(
            StudySpace(id = "1", name = "Noisy Hall", noiseLevel = 72.0, isAvailable = true),
            StudySpace(id = "2", name = "Quiet Pod", noiseLevel = 32.5, isAvailable = true),
            StudySpace(id = "3", name = "Silent Room (Closed)", noiseLevel = 22.0, isAvailable = false),
            StudySpace(id = "4", name = "Library Main", noiseLevel = 45.0, isAvailable = true)
        )

        val quietest = NoiseLevelUtils.findQuietestAvailableSpace(spaces)
        assertNotNull(quietest)
        assertEquals("Quiet Pod", quietest?.name)
        assertEquals(32.5, quietest?.noiseLevel ?: 0.0, 0.01)

        val unavailableOnly = listOf(StudySpace(id = "5", isAvailable = false))
        assertNull(NoiseLevelUtils.findQuietestAvailableSpace(unavailableOnly))
    }

    @Test
    fun testCalculateAverageNoise() {
        assertNull(NoiseLevelUtils.calculateCampusAverageDb(emptyList()))

        val spaces = listOf(
            StudySpace(id = "1", noiseLevel = 40.0),
            StudySpace(id = "2", noiseLevel = 60.0),
            StudySpace(id = "3", noiseLevel = 80.0)
        )
        val average = NoiseLevelUtils.calculateCampusAverageDb(spaces)
        assertNotNull(average)
        assertEquals(60.0, average ?: 0.0, 0.01)
    }

    @Test
    fun testFormatDb() {
        assertEquals("35", NoiseLevelUtils.formatDbToText(35.0))
        assertEquals("35.5", NoiseLevelUtils.formatDbToText(35.5))
    }

    @Test
    fun testUserRoleAndAdminPrivileges() {
        val student = User(email = "student@silentspot.edu", role = AppConstants.ROLE_STUDENT)
        assertFalse("Students must not have admin access", student.isAdmin)

        val defaultUser = User(email = "random@silentspot.edu")
        assertFalse("Default role must not have admin access", defaultUser.isAdmin)

        val admin = User(email = "admin@silentspot.edu", role = AppConstants.ROLE_ADMIN)
        assertTrue("Admins must have admin access", admin.isAdmin)

        val upperCaseAdmin = User(email = "admin@silentspot.edu", role = "ADMIN")
        assertTrue("Admin role check should be case-insensitive", upperCaseAdmin.isAdmin)
    }

    @Test
    fun testDeviceLogConsoleFormatting() {
        val legacyLog = DeviceLog(
            documentId = "log_10",
            status = "ONLINE",
            noiseLevel = 42.3,
            connectedNetwork = "CampusWiFi",
            wifiRssi = -55,
            uptimeSeconds = 120,
            ipAddress = "192.168.1.50"
        )
        assertEquals(
            "[log_10] ONLINE | 42.3 dB | CampusWiFi (-55dBm) | Uptime: 120s | IP: 192.168.1.50",
            legacyLog.formatLogLineForConsole()
        )

        val channelLog = legacyLog.copy(
            documentId = "log_11",
            status = "QUIET",
            sensorPin = 35L,
            rawVolts = 0.0312
        )
        assertTrue(channelLog.formatLogLineForConsole().contains("GPIO 35"))
        assertTrue(channelLog.formatLogLineForConsole().contains("Vpp: 0.031V"))
    }

    @Test
    fun testUserApprovalStatesAndDisplayName() {
        val pendingStudent = User(
            firstName = "Jane",
            lastName = "Doe",
            email = "jane@silentspot.edu",
            role = AppConstants.ROLE_STUDENT,
            approvalStatus = AppConstants.APPROVAL_PENDING
        )
        assertTrue(pendingStudent.isPendingApproval)
        assertFalse(pendingStudent.isApproved)
        assertFalse(pendingStudent.isRejected)
        assertEquals("Jane Doe", pendingStudent.getDisplayFullName())

        val approvedStudent = pendingStudent.copy(approvalStatus = AppConstants.APPROVAL_APPROVED)
        assertTrue(approvedStudent.isApproved)
        assertFalse(approvedStudent.isPendingApproval)
        assertFalse(approvedStudent.isRejected)

        val rejectedStudent = pendingStudent.copy(approvalStatus = AppConstants.APPROVAL_REJECTED)
        assertTrue(rejectedStudent.isRejected)
        assertFalse(rejectedStudent.isApproved)
        assertFalse(rejectedStudent.isPendingApproval)

        val admin = User(
            fullName = "Campus Admin",
            email = AppConstants.DEFAULT_ADMIN_EMAIL,
            role = AppConstants.ROLE_ADMIN,
            approvalStatus = AppConstants.APPROVAL_PENDING
        )
        assertTrue("Admins are always considered approved", admin.isApproved)
        assertFalse(admin.isPendingApproval)
        assertFalse(admin.isRejected)
        assertEquals("Campus Admin", admin.getDisplayFullName())
    }
}
