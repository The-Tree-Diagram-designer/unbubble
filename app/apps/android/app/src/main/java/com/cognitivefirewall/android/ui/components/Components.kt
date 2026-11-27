package com.cognitivefirewall.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R

/** Minimum touch target (Material / WCAG 2.5.8 guidance): 48dp. Heights grow with font scale. */
val MinTouch = 48.dp

/** The screen title, heavy and left-aligned, with the brush-stroke divider under it. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        BrushRule(Modifier.padding(top = 8.dp, bottom = 4.dp))
    }
}

/** A Swiss section: a thin rule on top, a bold title, the content on the page (no filled card, no shadow). */
@Composable
fun Section(title: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier = modifier.fillMaxWidth()) {
        HairRule()
        Column(Modifier.padding(top = 12.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = modifier)
}

@Composable
fun NoteText(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/**
 * A radio-style choice card. Selection state comes ONLY from the caller (no default selection
 * anywhere in the app); TalkBack announces it as a radio button with its selected state.
 */
@Composable
fun ChoiceCard(
    title: String,
    body: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    /** Optional one-line purpose shown between the title and the body. */
    lead: String? = null,
    extra: @Composable () -> Unit = {},
) {
    // Selected = 3 dp ink border, otherwise a 1 dp rule; 4 dp corners (theme shapes); card fill.
    val ink = com.cognitivefirewall.android.ui.theme.LocalUnbubbleColors.current
    val border = if (selected) BorderStroke(3.dp, ink.ink) else BorderStroke(1.dp, if (enabled) ink.text3 else ink.rule)
    OutlinedCard(modifier = modifier.fillMaxWidth(), border = border, colors = CardDefaults.outlinedCardColors(containerColor = ink.card)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(16.dp),
            verticalAlignment = Alignment.Top,
        ) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (lead != null) Text(lead, style = MaterialTheme.typography.bodyLarge)
                // A title-only choice (onboarding "did it pop up?") passes "": no empty body line under the title.
                if (body.isNotEmpty()) BodyText(body)
                extra()
            }
        }
    }
}

/** Groups ChoiceCards so TalkBack announces them as one radio group ("1 of 2"). */
@Composable
fun ChoiceGroup(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}

/** A whole-row switch (one large touch target, announced as a switch with its state). */
@Composable
fun SwitchRow(title: String, description: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouch)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description != null) NoteText(description)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A status line: colored dot + label + value, spoken as one sentence and announced on change. */
@Composable
fun StatusLine(label: String, value: String, on: Boolean, spoken: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .spokenAs(spoken)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 6.dp)
                .size(12.dp)
                .background(if (on) MaterialTheme.colorScheme.error else Color.Gray, CircleShape),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** An inline notice with a dismiss button. */
@Composable
fun MessageCard(text: String, onDismiss: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_ok)) }
        }
    }
}

/** A highlighted warning/notice block (not dismissible). */
@Composable
fun NoticeCard(text: String, modifier: Modifier = Modifier, title: String? = null) {
    // A quiet block with a thick ink bar on the left (Swiss), no shadow. [title]: an optional bold first line.
    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.tertiaryContainer, com.cognitivefirewall.android.ui.theme.ACorner)
            .height(androidx.compose.foundation.layout.IntrinsicSize.Min),
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** "Step 3 of 6" above an onboarding screen title (a plain text line; TalkBack reads it before the heading). */
@Composable
fun StepLine(number: Int, count: Int) {
    Kicker(stringResource(R.string.onboarding_step, number, count))
}

/** A soft, rounded example block ("Example" label + content) used for previews. Never shows real content. */
@Composable
fun PreviewBlock(content: @Composable () -> Unit) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Kicker(stringResource(R.string.preview_label), color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

/** A numbered instruction ("1." + text), each its own TalkBack stop. */
@Composable
fun NumberedStep(number: Int, text: String) {
    Row(Modifier.fillMaxWidth().spokenAs("$number. $text"), verticalAlignment = Alignment.Top) {
        Text("$number.", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.width(28.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}

/** Dialog body that scrolls, so long copy stays readable at 200% font scale. */
@Composable
fun DialogBody(text: String) {
    Column(Modifier.verticalScroll(rememberScrollState())) { Text(text) }
}

/**
 * A confirmation dialog. The confirm action never defaults: the user taps it explicitly. Dialogs whose
 * confirm records consent pass [consent] = true so obscured (tapjacked) taps are ignored.
 */
@Composable
fun ConfirmDialog(title: String, body: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit, consent: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (consent) RejectObscuredTouches()
            DialogBody(body)
        },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = MinTouch)) { Text(confirmLabel) } },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * The main button: Swiss red #E30613 with pure white bold text (4.88:1), 4 dp corners, the brutalist mark (3 dp
 * ink border + 5 dp hard shadow; warm white in dark mode), at least 52 dp high. The only red button; every other button is
 * outlined ([SecondaryButton]) or text in ink. The shadow's room is reserved by padding, so rows of buttons stay aligned.
 */
@Composable
fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val c = com.cognitivefirewall.android.ui.theme.LocalUnbubbleColors.current
    androidx.compose.material3.Button(
        onClick = onClick,
        modifier = modifier
            .padding(end = BrutalShadow, bottom = BrutalShadow)
            .then(
                if (enabled) {
                    Modifier.drawBehind {
                        val o = BrutalShadow.toPx()
                        val r = 4.dp.toPx()
                        drawRoundRect(c.shadow, topLeft = androidx.compose.ui.geometry.Offset(o, o), size = size, cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r))
                    }
                } else {
                    Modifier
                },
            )
            .heightIn(min = 52.dp),
        enabled = enabled,
        shape = com.cognitivefirewall.android.ui.theme.ACorner,
        border = BorderStroke(BrutalBorder, if (enabled) c.shadow else c.rule),
        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
            containerColor = com.cognitivefirewall.android.ui.theme.SwissRed,
            contentColor = Color.White,
        ),
        content = { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.labelLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold)) { content() } },
    )
}
