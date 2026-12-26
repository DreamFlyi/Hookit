package com.dreamfly.hookit.control

/** Only a task still owned by this host session may be rendered in its Activity. */
internal fun hostAdaptationVisible(packageName: String, session: String, state: AdaptationState?): Boolean =
    state?.hostWindow == true && state.packageName == packageName && state.hostSession == session

