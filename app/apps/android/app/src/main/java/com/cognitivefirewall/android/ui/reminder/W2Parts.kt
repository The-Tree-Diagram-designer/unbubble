package com.cognitivefirewall.android.ui.reminder

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cognitivefirewall.android.ui.components.BrushRule
import com.cognitivefirewall.android.ui.components.Logo9A
import com.cognitivefirewall.android.ui.components.PrimaryButton
import com.cognitivefirewall.android.ui.theme.LocalUnbubbleColors
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.launch

/*
 * Reminder-page parts with the ink accents. The page
 * head (logo, heavy title, meta line, brush stroke), the facts block (the consequence in bold with its key words in red,
 * then the plain fact line) and the main button whose tap pops the bubble before it acts. Colours only from ui/theme.
 */

/** Page head: the 9A logo and the big title, the meta line under it, then the brush stroke (ink accent b). */
@Composable
fun PageHead(title: String, meta: String?, modifier: Modifier = Modifier) {
    val c = LocalUnbubbleColors.current
    Column(modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Logo9A(36.dp)
            Text(title, fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp, color = c.text, modifier = Modifier.semantics { heading() })
        }
        if (meta != null) Text(meta, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = c.text2, modifier = Modifier.padding(top = 6.dp))
        BrushRule(Modifier.padding(top = 10.dp))
    }
}

/**
 * The first characters every consequence line shares ("关系到" / "Relates to "): what follows them are the key words shown
 * in red (red only for the main button and the key consequence words). Read from the resources, so no wording is
 * hard-coded; if the lines share no prefix, nothing is red.
 */
@Composable
private fun consequencePrefixLength(): Int {
    val res = androidx.compose.ui.platform.LocalResources.current
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    return remember(res, config) {
        val all = ConsequenceKey.entries.map { res.getString(ReminderText.consequence(it)) }
        var n = all.minOf { it.length }
        for (s in all) n = minOf(n, s.commonPrefixWith(all.first()).length)
        n
    }
}

/** The facts block: the consequence in bold (key words in red), then the one plain fact line. */
@Composable
fun FactsBlock(consequence: String?, fact: String?) {
    val c = LocalUnbubbleColors.current
    val prefix = consequencePrefixLength()
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        if (consequence != null) {
            val keyStart = prefix.coerceAtMost(consequence.length)
            val body = consequence.trimEnd('。', '.', ' ')
            val text = buildAnnotatedString {
                append(consequence.substring(0, keyStart))
                if (keyStart < body.length) withStyle(SpanStyle(color = c.redText)) { append(body.substring(keyStart)) }
                append(consequence.substring(maxOf(keyStart, body.length)))
            }
            Text(text, fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.Black, color = c.text)
        }
        if (fact != null) {
            Text(fact, fontSize = 16.sp, lineHeight = 25.sp, color = c.text2, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** The main button with the "pop": an ink-ringed bubble grows, bursts into dots, then [onDone] runs. */
@Composable
fun PopButton(label: String, onDone: () -> Unit) {
    val c = LocalUnbubbleColors.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    var popping by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().heightIn(min = 54.dp), contentAlignment = Alignment.Center) {
        PrimaryButton(
            onClick = {
                if (popping) return@PrimaryButton
                popping = true
                scope.launch {
                    progress.snapTo(0f)
                    progress.animateTo(1f, tween(durationMillis = 720))
                    popping = false
                    onDone()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(label) }
        if (popping) {
            Canvas(Modifier.size(120.dp)) {
                val p = progress.value
                val center = Offset(size.width / 2, size.height / 2)
                val r = 26.dp.toPx()
                if (p < 0.5f) {
                    val t = p / 0.5f
                    val scale = 0.25f + 0.89f * t
                    val a = if (t < 0.85f) 0.95f else 0.95f * (1 - (t - 0.85f) / 0.15f)
                    drawCircle(c.card, radius = r * scale, center = center, alpha = a)
                    drawCircle(c.ink, radius = r * scale, center = center, alpha = a, style = Stroke(width = 2.5.dp.toPx()))
                } else {
                    val t = (p - 0.5f) / 0.5f
                    for (i in 0 until 8) {
                        val angle = Math.toRadians(i * 45.0 + 22.5)
                        val d = (24 + 22 * t) * density
                        drawCircle(c.ink, radius = 3.5.dp.toPx() * (1 - 0.7f * t), center = center + Offset((cos(angle) * d).toFloat(), (sin(angle) * d).toFloat()), alpha = 1 - t)
                    }
                }
            }
        }
    }
}
