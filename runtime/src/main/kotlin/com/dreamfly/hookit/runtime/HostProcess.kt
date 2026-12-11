package com.dreamfly.hookit.runtime

/**
 * The current process name, resolved without ever throwing.
 *
 * `Application.getProcessName` only exists on API 28+; on older hosts it raises
 * `NoSuchMethodError` and every caller that compared it against the package name silently
 * failed — which is exactly how rule installation and Dex extraction used to die on 7.x/8.x.
 * `/proc/self/cmdline` is the value the framework itself reads.
 */
internal object HostProcess {
    fun name(): String = runCatching { android.app.Application.getProcessName() }
        .getOrNull()?.takeIf(String::isNotEmpty)
        ?: runCatching { java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000').trim() }
            .getOrDefault("")

    /** Process name for policy checks; an unknown name is treated as the main process. */
    fun nameOr(packageName: String): String = name().ifEmpty { packageName }
}
