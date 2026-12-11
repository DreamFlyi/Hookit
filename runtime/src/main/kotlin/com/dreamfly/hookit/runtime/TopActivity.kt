package com.dreamfly.hookit.runtime

/**
 * The Activity that is currently resumed, read from `ActivityThread`'s record table.
 *
 * Detail pages hand their jump to a shared router that keeps a `Context`, which is frequently
 * the application context rather than the Activity. In that case the hook's receiver is
 * `android.app.ContextImpl`, so the only way to know the page the jump came from is the
 * framework's own activity records. Both fields are read reflectively and every failure is
 * "unknown" rather than a crash.
 */
internal object TopActivity {
    fun resumedName(): String? = runCatching {
        val thread = Class.forName("android.app.ActivityThread")
            .getDeclaredMethod("currentActivityThread").invoke(null) ?: return null
        val records = field(thread, "mActivities") as? Map<*, *> ?: return null
        resumedRecord(records.values.filterNotNull())
            ?.let { field(it, "activity") as? android.app.Activity }
            ?.javaClass?.name
    }.getOrNull()

    /** Android's ActivityClientRecord tracks paused/stopped, not a field named resumed. */
    internal fun resumedRecord(records: Collection<Any>): Any? {
        val resumed = records.filter { record ->
            field(record, "paused") == false && field(record, "stopped") != true
        }
        // Multiple activities can be resumed in multi-window mode. Never guess from table order:
        // picking a background detail page would also block unrelated ordinary browser launches.
        return resumed.singleOrNull { field(it, "isTopResumedActivity") == true } ?: resumed.singleOrNull()
    }

    private fun field(target: Any, name: String): Any? {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            try {
                return type.getDeclaredField(name).apply { isAccessible = true }.get(target)
            } catch (_: NoSuchFieldException) {
                type = type.superclass
            }
        }
        return null
    }
}
