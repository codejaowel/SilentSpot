package com.example.silentspot

import com.example.silentspot.data.model.DeviceLog
import com.example.silentspot.data.model.StudySpace
import com.example.silentspot.data.model.User
import com.example.silentspot.utils.Constants
import com.example.silentspot.utils.NoiseLevelUtils
import com.example.silentspot.utils.PasswordUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun testPasswordHashingAndVerification() {
        val rawPassword = "StudentPassword2026"
        val hash = PasswordUtils.hash(rawPassword)

        assertTrue(hash.isNotEmpty())
        assertEquals(64, hash.length)

        assertTrue(PasswordUtils.verify(rawPassword, hash))
        assertFalse(PasswordUtils.verify("WrongPassword", hash))
        assertTrue(PasswordUtils.verify("plainText123", "plainText123"))
    }

    @Test
    fun testNoiseLevelClassification() {
        assertEquals(Constants.STATUS_QUIET, NoiseLevelUtils.classify(25.0))
        assertEquals(Constants.STATUS_QUIET, NoiseLevelUtils.classify(55.0))
        assertEquals(Constants.STATUS_QUIET, NoiseLevelUtils.classify(60.0))

        assertEquals(Constants.STATUS_MODERATE, NoiseLevelUtils.classify(60.1))
        assertEquals(Constants.STATUS_MODERATE, NoiseLevelUtils.classify(65.0))
        assertEquals(Constants.STATUS_MODERATE, NoiseLevelUtils.classify(69.9))

        assertEquals(Constants.STATUS_NOISY, NoiseLevelUtils.classify(70.0))
        assertEquals(Constants.STATUS_NOISY, NoiseLevelUtils.classify(70.1))
        assertEquals(Constants.STATUS_NOISY, NoiseLevelUtils.classify(85.0))
    }

    @Test
    fun testFindQuietestStudySpace() {
        val spaces = listOf(
            StudySpace(id = "1", name = "Noisy Hall", noiseLevel = 72.0, isAvailable = true),
            StudySpace(id = "2", name = "Quiet Pod", noiseLevel = 32.5, isAvailable = true),
            StudySpace(id = "3", name = "Silent Room (Closed)", noiseLevel = 22.0, isAvailable = false),
            StudySpace(id = "4", name = "Library Main", noiseLevel = 45.0, isAvailable = true)
        )

        val quietest = NoiseLevelUtils.findQuietest(spaces)
        assertNotNull(quietest)
        assertEquals("Quiet Pod", quietest?.name)
        assertEquals(32.5, quietest?.noiseLevel ?: 0.0, 0.01)

        val unavailableOnly = listOf(StudySpace(id = "5", isAvailable = false))
        assertNull(NoiseLevelUtils.findQuietest(unavailableOnly))
    }

    @Test
    fun testCalculateAverageNoise() {
        assertNull(NoiseLevelUtils.calculateAverageNoise(emptyList()))

        val spaces = listOf(
            StudySpace(id = "1", noiseLevel = 40.0),
            StudySpace(id = "2", noiseLevel = 60.0),
            StudySpace(id = "3", noiseLevel = 80.0)
        )
        val average = NoiseLevelUtils.calculateAverageNoise(spaces)
        assertNotNull(average)
        assertEquals(60.0, average ?: 0.0, 0.01)
    }

    @Test
    fun testFormatDb() {
        assertEquals("35", NoiseLevelUtils.formatDb(35.0))
        assertEquals("35.5", NoiseLevelUtils.formatDb(35.5))
    }

    @Test
    fun testUserRoleAndAdminPrivileges() {
        val student = User(email = "student@silentspot.edu", role = Constants.ROLE_STUDENT)
        assertFalse("Students must not have admin access", student.isAdmin)

        val defaultUser = User(email = "random@silentspot.edu")
        assertFalse("Default role must not have admin access", defaultUser.isAdmin)

        val admin = User(email = "admin@silentspot.edu", role = Constants.ROLE_ADMIN)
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
        assertFalse(legacyLog.hasDualMicData)
        assertEquals(
            "[log_10] ONLINE | 42.3 dB | CampusWiFi (-55dBm) | Uptime: 120s | IP: 192.168.1.50",
            legacyLog.toConsoleLine()
        )

        val dualMicLog = legacyLog.copy(
            documentId = "log_11",
            mic1Db = 41.0,
            mic1Status = "QUIET",
            mic2Db = 43.4,
            mic2Status = "QUIET",
            combineMethod = "ENERGY_AVG"
        )
        assertTrue(dualMicLog.hasDualMicData)
        assertTrue(dualMicLog.toConsoleLine().contains("M1:41.0dB(QUIET)"))
        assertTrue(dualMicLog.toConsoleLine().contains("M2:43.4dB(QUIET)"))
    }
}
