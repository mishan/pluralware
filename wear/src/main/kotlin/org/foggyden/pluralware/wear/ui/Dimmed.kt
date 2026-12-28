package org.foggyden.pluralware.wear.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeTextDefaults
import org.foggyden.pluralware.wear.ui.theme.PluralWareTheme

/**
 * Whether the wrist is down. From Wear OS 6 the app then stays in front and resumed, on a
 * dimmed screen others can read.
 */
val LocalDimmed = compositionLocalOf { false }

/** The whole app, whichever screen it's on. */
@Composable
fun DimmingApp(content: @Composable () -> Unit) = PluralWareTheme {
    CompositionLocalProvider(LocalDimmed provides rememberDimmed()) { HiddenWhenDimmed(content) }
}

@Composable
private fun rememberDimmed(): Boolean {
    val context = LocalContext.current
    val power = context.getSystemService(PowerManager::class.java)
    var dimmed by remember { mutableStateOf(!power.isInteractive) }
    DisposableEffect(Unit) {
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                dimmed = intent.action == Intent.ACTION_SCREEN_OFF
            }
        }
        context.registerReceiver(
            screen,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) },
        )
        // It may have changed before this was listening.
        dimmed = !power.isInteractive
        onDispose { context.unregisterReceiver(screen) }
    }
    return dimmed
}

/** [content], or just the time while dimmed. A window of its own inside [DimmingApp], such as a dialog, needs this too. */
@Composable
fun HiddenWhenDimmed(content: @Composable () -> Unit) {
    val dimmed = LocalDimmed.current
    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colors.background)) {
        // Kept, so the screen is as it was when the wrist comes up.
        Box(modifier = if (dimmed) Modifier.alpha(0f).clearAndSetSemantics { } else Modifier) { content() }
        if (dimmed) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    TimeTextDefaults.timeSource(TimeTextDefaults.timeFormat()).currentTime,
                    style = MaterialTheme.typography.display1,
                    color = MaterialTheme.colors.onSurfaceVariant,
                )
                Text("PluralWare", style = MaterialTheme.typography.caption1, color = MaterialTheme.colors.onSurfaceVariant)
            }
        }
    }
}
