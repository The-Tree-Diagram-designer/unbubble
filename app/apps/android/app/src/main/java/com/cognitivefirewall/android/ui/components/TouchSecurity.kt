package com.cognitivefirewall.android.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * Tapjacking hardening for consent UI: while this is composed, the hosting window's root
 * view drops touches that pass through another app's (partly) covering window
 * (`View.setFilterTouchesWhenObscured`). Used only on screens/dialogs whose tap records consent
 * (Global Protection disclosure, pre-session disclosure, "Allow Anyway" for a sensitive app), so an
 * overlay cannot trick the user into agreeing. Set on the ROOT view: AndroidComposeView handles touches
 * itself, while ViewGroup.dispatchTouchEvent of the root applies the filter. The previous value is
 * restored on dispose. Behavior with real overlays is UNVERIFIED; Android 12+ additionally
 * blocks touches through untrusted overlays by default.
 */
@Composable
fun RejectObscuredTouches() {
    val root = LocalView.current.rootView
    DisposableEffect(root) {
        val previous = root.filterTouchesWhenObscured
        root.filterTouchesWhenObscured = true
        onDispose { root.filterTouchesWhenObscured = previous }
    }
}
