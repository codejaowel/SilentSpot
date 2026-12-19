package com.example.silentspot.utils

import android.text.format.DateUtils
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.silentspot.R
import com.example.silentspot.data.model.StudySpace
import com.google.firebase.Timestamp
import java.text.SimpleDateFormat
import java.util.Locale

object NoiseLevelUtils {

    fun getNoiseStatusLabel(decibels: Double): String = when {
        decibels <= AppConstants.QUIET_MAX_DB -> AppConstants.STATUS_QUIET
        decibels < AppConstants.NOISY_MIN_DB -> AppConstants.STATUS_MODERATE
        else -> AppConstants.STATUS_NOISY
    }

    fun getStatusColorRes(status: String): Int = when (status) {
        AppConstants.STATUS_QUIET -> R.color.colorQuiet
        AppConstants.STATUS_MODERATE -> R.color.colorModerate
        AppConstants.STATUS_NOISY -> R.color.colorNoisy
        else -> R.color.colorTextMuted
    }

    private fun getStatusBadgeBackgroundRes(status: String): Int = when (status) {
        AppConstants.STATUS_MODERATE -> R.drawable.bg_status_moderate
        AppConstants.STATUS_NOISY -> R.drawable.bg_status_noisy
        else -> R.drawable.bg_status_quiet
    }

    fun TextView.applyNoiseStatusToBadge(decibels: Double): String {
        val status = getNoiseStatusLabel(decibels)
        text = status
        setBackgroundResource(getStatusBadgeBackgroundRes(status))
        setTextColor(ContextCompat.getColor(context, getStatusColorRes(status)))
        return status
    }

    fun formatTimestampToReadableTime(timestamp: Timestamp?): String {
        val timestampMillis = timestamp?.toDate()?.time ?: return "Unknown"
        val elapsedMillis = System.currentTimeMillis() - timestampMillis
        return when {
            elapsedMillis < DateUtils.MINUTE_IN_MILLIS -> "Just now"
            elapsedMillis < DateUtils.HOUR_IN_MILLIS -> "${elapsedMillis / DateUtils.MINUTE_IN_MILLIS} min ago"
            elapsedMillis < DateUtils.DAY_IN_MILLIS -> SimpleDateFormat("h:mm a", Locale.getDefault()).format(timestampMillis)
            else -> SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(timestampMillis)
        }
    }

    fun calculateCampusAverageDb(studySpaces: List<StudySpace>): Double? {
        if (studySpaces.isEmpty()) return null
        return studySpaces.map { it.noiseLevel }.average()
    }

    fun findQuietestAvailableSpace(studySpaces: List<StudySpace>): StudySpace? =
        studySpaces.filter { it.isAvailable }.minByOrNull { it.noiseLevel }

    fun formatDbToText(decibels: Double): String =
        if (decibels % 1.0 == 0.0) decibels.toLong().toString()
        else String.format(Locale.getDefault(), "%.1f", decibels)

    fun calculateNoiseProgressPercent(decibels: Double, threshold: Int): Int {
        val maxScaleDb = maxOf(threshold.toDouble(), AppConstants.NOISY_MIN_DB) * 1.5
        return (decibels / maxScaleDb * 100).toInt().coerceIn(0, 100)
    }
}
