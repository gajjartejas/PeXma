package com.gajjartejas.expenses.core.ui

import android.os.Build
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Lets the page follow the finger during a back gesture on OnePlus phones. Call it once the window is attached.
 *
 * Android leaves it to the app to follow the finger from its own touch events, and marks the window for this while
 * attaching it. OxygenOS 17 keeps touches that start at the edge of the screen to itself, so the app hears that a
 * gesture has begun and nothing more until it ends. Setting the window's attributes again drops that mark, which isn't
 * part of them, and the system then reports the movement itself, as it does for windows without the mark.
 */
fun Window.reportBackGestures() {
    if (Build.MANUFACTURER.equals("OnePlus", ignoreCase = true)) attributes = attributes
}

/** [reportBackGestures] for a sheet, which has a window of its own. Belongs in the sheet's content. */
@Composable
fun ReportBackGestures() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    LaunchedEffect(window) { window?.reportBackGestures() }
}
