package com.dreamfly.hookit.control

data class InstalledApp(val packageName: String, val label: String, val versionName: String,
    val versionCode: Long, val system: Boolean, val installed: Boolean = true)
