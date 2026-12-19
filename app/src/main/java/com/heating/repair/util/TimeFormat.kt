package com.heating.repair.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TimeFormat {

    private val fullFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
    private val shortFormat = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
    private val csvFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)

    @Synchronized
    fun full(timestamp: Long?): String =
        if (timestamp == null || timestamp <= 0L) "" else fullFormat.format(Date(timestamp))

    @Synchronized
    fun short(timestamp: Long?): String =
        if (timestamp == null || timestamp <= 0L) "" else shortFormat.format(Date(timestamp))

    @Synchronized
    fun csv(timestamp: Long?): String =
        if (timestamp == null || timestamp <= 0L) "" else csvFormat.format(Date(timestamp))
}
