package com.cognitivefirewall.testbed

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.os.Handler

/** Shell-only fixture controls on every supported API. Export flags were added in API 33. */
@SuppressLint("UnspecifiedRegisterReceiverFlag") // legacy branch is guarded; DUMP is required in both branches
@Suppress("DEPRECATION")
internal fun Context.registerDumpReceiver(receiver: BroadcastReceiver, action: String, handler: Handler? = null) {
    val filter = IntentFilter(action)
    if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Manifest.permission.DUMP, handler, Context.RECEIVER_EXPORTED)
    else registerReceiver(receiver, filter, Manifest.permission.DUMP, handler)
}
