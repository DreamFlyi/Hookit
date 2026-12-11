package com.dreamfly.hookit.core

/**
 * Filesystem paths that belong to a hidden package. Detectors corroborate a package by looking at
 * its directories when PackageManager no longer lists it, so these paths answer "absent" too.
 * Ignorable code points (zero-width characters, soft hyphen, variation selectors) are removed
 * before matching: storage layers accept them, and a naive name filter would miss the directory.
 */
object HiddenPackagePaths {
    private val ignorable = setOf('\u00AD', '\u200B', '\u200C', '\u200D', '\u2060', '\uFEFF', '\uFFA0') +
        ('\uFE00'..'\uFE0F').toSet()

    fun stripIgnorable(text: String): String = text.filter { it !in ignorable }

    fun matches(path: String, packages: Collection<String>): Boolean {
        if (packages.isEmpty() || path.length !in 4..4096 || !path.startsWith('/')) return false
        val segments = stripIgnorable(path).split('/')
        fun at(index: Int) = segments.getOrNull(index)
        // "/data/app/~~random/<pkg>-<suffix>" and the legacy "/data/app/<pkg>-<suffix>".
        fun installDir(index: Int): Boolean {
            val segment = at(index) ?: return false
            return packages.any { pkg -> segment == pkg || segment.startsWith("$pkg-") }
        }
        val androidChild = at(4) == "Android" && (at(5) == "data" || at(5) == "obb")
        return when {
            at(1) == "data" && at(2) == "data" -> installDir(3)
            at(1) == "data" && (at(2) == "user" || at(2) == "user_de") -> installDir(4)
            at(1) == "data" && at(2) == "app" -> installDir(3) || (at(3)?.startsWith("~~") == true && installDir(4))
            at(1) == "storage" && at(2) == "emulated" && androidChild -> installDir(6)
            at(1) == "storage" && at(2) == "self" && at(3) == "primary" && at(4) == "Android" && (at(5) == "data" || at(5) == "obb") -> installDir(6)
            at(1) == "sdcard" && at(2) == "Android" && (at(3) == "data" || at(3) == "obb") -> installDir(4)
            else -> false
        }
    }
}
