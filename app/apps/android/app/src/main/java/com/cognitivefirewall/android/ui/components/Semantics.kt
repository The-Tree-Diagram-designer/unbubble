package com.cognitivefirewall.android.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/*
 * The ONLY main-source file allowed to mention Compose's `contentDescription` (see
 * NodeAccessSourceAuditTest). It WRITES our own UI's semantics for TalkBack; it never reads another
 * app's accessibility nodes or events. Keep it free of android.view.accessibility imports.
 */

/** Replaces the spoken label of this element and merges its children into one node. */
fun Modifier.spokenAs(label: String): Modifier = semantics(mergeDescendants = true) { contentDescription = label }
