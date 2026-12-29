package com.openlauncher.app.service

import android.inputmethodservice.InputMethodService
import android.view.View

/**
 * Empty input method that is only ever *enabled*, never selected.
 *
 * The Autochips QuickBootManager force-stops every package on ACC off except those on
 * a read-only vendor list, the live wallpaper and any package that provides an enabled
 * input method. Enabling this (adb: `ime enable gr.auris.launcher/com.openlauncher.app.service.KeepAliveIme`)
 * keeps the launcher alive through sleep, so it is on screen instantly on wake instead
 * of cold-starting.
 */
class KeepAliveIme : InputMethodService() {
    override fun onCreateInputView(): View = View(this)
    override fun onEvaluateFullscreenMode(): Boolean = false
}
