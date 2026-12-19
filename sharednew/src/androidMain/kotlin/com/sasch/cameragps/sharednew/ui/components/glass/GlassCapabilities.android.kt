package com.sasch.cameragps.sharednew.ui.components.glass

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

@Composable
actual fun rememberGlassCapabilities(): GlassCapabilities {
    val context = LocalContext.current
    val view = LocalView.current
    val sdkInt = Build.VERSION.SDK_INT
    val lowRam = remember(context) { readLowRamDevice(context) }
    var hardwareAccelerated by remember(view) { mutableStateOf(readHardwareAccelerated(view)) }
    var powerSave by remember(context) { mutableStateOf(readPowerSaveMode(context)) }

    DisposableEffect(view) {
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                hardwareAccelerated = readHardwareAccelerated(v)
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        runCatching {
            view.addOnAttachStateChangeListener(listener)
            hardwareAccelerated = readHardwareAccelerated(view)
        }
        onDispose {
            runCatching { view.removeOnAttachStateChangeListener(listener) }
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                powerSave = readPowerSaveMode(ctx ?: context)
            }
        }
        val registered = runCatching {
            val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            true
        }.getOrDefault(false)
        powerSave = readPowerSaveMode(context)
        onDispose {
            if (registered) {
                runCatching { context.unregisterReceiver(receiver) }
            }
        }
    }

    return remember(sdkInt, hardwareAccelerated, lowRam, powerSave) {
        GlassCapabilities(
            sdkInt = sdkInt,
            hardwareAccelerated = hardwareAccelerated,
            lowRam = lowRam,
            powerSave = powerSave,
        )
    }
}

private fun readHardwareAccelerated(view: View?): Boolean =
    runCatching { view?.isHardwareAccelerated ?: false }.getOrDefault(false)

private fun readLowRamDevice(context: Context?): Boolean =
    runCatching {
        val manager = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        manager?.isLowRamDevice ?: false
    }.getOrDefault(false)

private fun readPowerSaveMode(context: Context?): Boolean =
    runCatching {
        val manager = context?.getSystemService(Context.POWER_SERVICE) as? PowerManager
        manager?.isPowerSaveMode ?: false
    }.getOrDefault(false)
