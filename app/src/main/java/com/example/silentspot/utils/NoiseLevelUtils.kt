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

    fun classify(decibels: Double): String = when {
        decibels <= Constants.QUIET_MAX_DB -> Constants.STATUS_QUIET
        decibels < Constants.NOISY_MIN_DB -> Constants.STATUS_MODERATE
        else -> Constants.STATUS_NOISY
    }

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

    fun TextView.applyStatus(decibels: Double): String {
        val status = classify(decibels)
        text = status
        setBackgroundResource(statusBackground(status))
        setTextColor(ContextCompat.getColor(context, statusColor(status)))
        return status
    }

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

    fun calculateAverageNoise(studySpaces: List<StudySpace>): Double? {
        if (studySpaces.isEmpty()) return null
        return studySpaces.map { it.noiseLevel }.average()
    }

    fun findQuietest(studySpaces: List<StudySpace>): StudySpace? =
        studySpaces.filter { it.isAvailable }.minByOrNull { it.noiseLevel }

    fun formatDb(decibels: Double): String =
        if (decibels % 1.0 == 0.0) decibels.toLong().toString()
        else String.format(Locale.getDefault(), "%.1f", decibels)

    fun progress(decibels: Double, threshold: Int): Int {
        val maxScaleDb = maxOf(threshold.toDouble(), Constants.NOISY_MIN_DB) * 1.5
        return (decibels / maxScaleDb * 100).toInt().coerceIn(0, 100)
    }
}
