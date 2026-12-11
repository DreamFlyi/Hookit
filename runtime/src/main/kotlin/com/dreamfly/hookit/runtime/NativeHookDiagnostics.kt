package com.dreamfly.hookit.runtime

import java.util.concurrent.Callable

object NativeHookDiagnostics {
    /** The module and demo APK have separate class loaders. Callable crosses that boundary. */
    fun bindDemo(loader: ClassLoader, moduleApk: String) {
        val activity = Class.forName("com.dreamfly.hookit.demo.DemoActivity", false, loader)
        activity.getField("nativeHookProbe").set(null, Callable {
            NativeMemory.load(moduleApk, null)
            if (NativeMemory.available) NativeMemory.nativeHookDiagnostics(true)
            else "原生库加载失败：${NativeMemory.failure.orEmpty()}"
        })
    }
}
