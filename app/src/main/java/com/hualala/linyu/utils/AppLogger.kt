package com.hualala.linyu.utils

import android.content.Context

/** Deliberately no log file, logcat, crash reporting, or transmission of session data. */
@Suppress("UNUSED_PARAMETER")
object AppLogger {
    fun init(context: Context) {}
    fun i(msg: String) {}
    fun d(msg: String) {}
    fun w(msg: String) {}
    fun e(msg: String, tr: Throwable? = null) {}
}
