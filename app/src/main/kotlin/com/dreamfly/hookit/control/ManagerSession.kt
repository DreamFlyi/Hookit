package com.dreamfly.hookit.control

import android.content.Context
import android.os.Looper

/** The UI and host requests share one coordinator, including while the manager Activity is absent. */
internal object ManagerSession {
    private var controller: ManagerController? = null
    fun get(context: Context): ManagerController {
        check(Looper.myLooper() == Looper.getMainLooper())
        return controller ?: ManagerController(context.applicationContext).also { controller = it }
    }
}
