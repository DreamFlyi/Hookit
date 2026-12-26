package com.google.android.apps.youtube.app.red.presenter

/** Method-contract fixture only; tests never construct an Android View on the host JVM. */
class CompactYpcOfferModuleView(context: android.content.Context) : android.view.View(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = Unit
}
