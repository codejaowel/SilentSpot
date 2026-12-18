package com.example.silentspot.utils

import android.text.format.DateUtils
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.silentspot.R
import com.example.silentspot.data.model.StudySpace
import com.google.firebase.Timestamp
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Provides helper functions for classifying decibel levels, formatting timestamps
 * and dB values, computing campus averages, finding the quietest study space,
 * and styling UI status badges.
 */
object NoiseLevelUtils {

    /**
     * PURPOSE: Classifies a decibel measurement into QUIET, MODERATE, or NOISY.
     * INPUT: `decibels` (Double) representing the ambient sound level in dB.
     * PROCESS: Applies thresholds: <= 60.0 dB is QUIET, 60.1–69.9 dB is MODERATE, >= 70.0 dB is NOISY.
     * OUTPUT: Status constant string (`QUIET`, `MODERATE`, or `NOISY`).
     * CALLS: Constants.QUIET_MAX_DB, Constants.NOISY_MIN_DB, and status constants.
     */
    fun classify(decibels: Double): String = when {
        decibels <= Constants.QUIET_MAX_DB -> Constants.STATUS_QUIET
        decibels < Constants.NOISY_MIN_DB -> Constants.STATUS_MODERATE
        else -> Constants.STATUS_NOISY
    }

    /**
     * PURPOSE: Maps a noise status string to its corresponding color resource ID.
     * INPUT: `status` string (`QUIET`, `MODERATE`, or `NOISY`).
     * PROCESS: Selects green for QUIET, amber for MODERATE, red for NOISY, or muted gray as fallback.
     * OUTPUT: Android color resource ID.
     * CALLS: Constants status strings and R.color resources.
     */
    fun statusColor(status: String): Int = when (status) {
        Constants.STATUS_QUIET -> R.color.colorQuiet
        Constants.STATUS_MODERATE -> R.color.colorModerate
        Constants.STATUS_NOISY -> R.color.colorNoisy
        else -> R.color.colorTextMuted
    }

    private fun statusBackground(status: String): Int = when (status) {
        Constants.STATUS_MODERATE -> R.drawable.bg_status_moderate
        Constants.STATUS_NOISY -> R.drawable.bg_status_noisy
        else -> R.drawable.bg_status_quiet
    }

    /**
     * PURPOSE: Updates a TextView badge with the noise classification label, background pill, and text color.
     * INPUT: Receiver `TextView` and `decibels` (Double) reading.
     * PROCESS: Classifies `decibels`, sets text, background drawable, and text color on the badge.
     * OUTPUT: Returns the computed status label string (`QUIET`, `MODERATE`, or `NOISY`).
     * CALLS: classify(), statusBackground(), statusColor(), and ContextCompat.getColor().
     */
    fun TextView.applyStatus(decibels: Double): String {
        val status = classify(decibels)
        text = status
        setBackgroundResource(statusBackground(status))
        setTextColor(ContextCompat.getColor(context, statusColor(status)))
        return status
    }

    /**
     * PURPOSE: Converts a Firestore Timestamp into a short human-readable relative or clock time.
     * INPUT: Nullable `timestamp` (Firestore Timestamp).
     * PROCESS: Compares `timestamp` with current device time to show "Just now", minutes ago, time today, or date/time.
     * OUTPUT: Formatted time string, or "Unknown" when timestamp is null.
     * CALLS: DateUtils constants and SimpleDateFormat.
     */
    fun formatTimestamp(timestamp: Timestamp?): String {
        val timestampMillis = timestamp?.toDate()?.time ?: return "Unknown"
        val elapsedMillis = System.currentTimeMillis() - timestampMillis
        return when {
            elapsedMillis < DateUtils.MINUTE_IN_MILLIS -> "Just now"
            elapsedMillis < DateUtils.HOUR_IN_MILLIS -> "${elapsedMillis / DateUtils.MINUTE_IN_MILLIS} min ago"
            elapsedMillis < DateUtils.DAY_IN_MILLIS -> SimpleDateFormat("h:mm a", Locale.getDefault()).format(timestampMillis)
            else -> SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(timestampMillis)
        }
    }

    /**
     * PURPOSE: Calculates the campus-wide average ambient noise level across monitored spaces.
     * INPUT: `studySpaces` list of StudySpace objects.
     * PROCESS: Returns null if the list is empty; otherwise averages each space's `noiseLevel`.
     * OUTPUT: Average noise in dB (Double), or null when no study spaces exist.
     * CALLS: Kotlin collection `.average()`.
     */
    fun calculateAverageNoise(studySpaces: List<StudySpace>): Double? {
        if (studySpaces.isEmpty()) return null
        return studySpaces.map { it.noiseLevel }.average()
    }

    /**
     * PURPOSE: Finds the quietest study space that is currently marked available.
     * INPUT: `studySpaces` list of StudySpace objects.
     * PROCESS: Filters for spaces with `isAvailable == true` and selects the one with the lowest `noiseLevel`.
     * OUTPUT: Quietest available StudySpace, or null if none are available.
     * CALLS: Kotlin collection `.filter()` and `.minByOrNull()`.
     */
    fun findQuietest(studySpaces: List<StudySpace>): StudySpace? =
        studySpaces.filter { it.isAvailable }.minByOrNull { it.noiseLevel }

    /**
     * PURPOSE: Formats a decibel number cleanly without trailing `.0` for whole numbers.
     * INPUT: `decibels` (Double) reading.
     * PROCESS: Formats whole numbers as integers (e.g., "35") and fractional values to one decimal place (e.g., "35.5").
     * OUTPUT: Formatted numeric string without the "dB" unit.
     * CALLS: String.format with Locale.getDefault().
     */
    fun formatDb(decibels: Double): String =
        if (decibels % 1.0 == 0.0) decibels.toLong().toString()
        else String.format(Locale.getDefault(), "%.1f", decibels)

    /**
     * PURPOSE: Computes a 0–100 progress percentage for the detail screen's noise level bar.
     * INPUT: Current `decibels` (Double) and room `threshold` (Int).
     * PROCESS: Scales `decibels` against 1.5x the maximum of `threshold` and `NOISY_MIN_DB`, clamped to 0..100.
     * OUTPUT: Integer progress value between 0 and 100.
     * CALLS: Constants.NOISY_MIN_DB.
     */
    fun progress(decibels: Double, threshold: Int): Int {
        val maxScaleDb = maxOf(threshold.toDouble(), Constants.NOISY_MIN_DB) * 1.5
        return (decibels / maxScaleDb * 100).toInt().coerceIn(0, 100)
    }
}
