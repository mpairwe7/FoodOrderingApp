package me.mpairwelauben.food.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Where the system draws over the app: the status and navigation bars, and the camera cutout, which sits at the
 * side in landscape. Material 3 1.3 leaves the cutout out of its defaults, so every screen passes these instead.
 */
val screenInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

val topBarInsets: WindowInsets
    @Composable get() = screenInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)

/** Forms and receipts stop growing here, so a tablet or desktop window gets margins instead of stretched fields. */
fun Modifier.readingWidth(): Modifier = widthIn(max = 600.dp).fillMaxWidth()
