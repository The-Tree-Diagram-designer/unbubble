package com.cognitivefirewall.android.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.freetier.law.LawEngine
import com.cognitivefirewall.android.platform.models.AssetModelProvider
import com.cognitivefirewall.android.platform.models.ModelBundle
import com.cognitivefirewall.android.platform.models.ModelLayer
import com.cognitivefirewall.android.ui.components.BodyText
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.ScreenTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val AboutButton = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

/** The models line of the About page: what the bundle index in this APK says, read once off the main thread. */
private sealed interface ModelsInfo {
    data object Loading : ModelsInfo
    data object None : ModelsInfo
    data class Bundle(val bundle: ModelBundle) : ModelsInfo
}

/**
 * Settings › About: app version, model version (from the bundle index in the APK), the law code the on-device law program
 * follows, "everything stays on the phone", the way to the plain-language guide and to the open-source licenses. Shows nothing
 * typed or read.
 */
@Composable
internal fun AboutScreen(onLicenses: () -> Unit, onHowItDecides: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val models by produceState<ModelsInfo>(ModelsInfo.Loading, context) {
        value = withContext(Dispatchers.IO) { AssetModelProvider.create(context).bundle() }?.let { ModelsInfo.Bundle(it) } ?: ModelsInfo.None
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenTitle(stringResource(R.string.about_title))
        BodyText(stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
        com.cognitivefirewall.android.ui.components.NoticeCard(stringResource(R.string.preview_notice_body), title = stringResource(R.string.preview_notice_title))
        // The edition line shows only on a full (two-layer) build; a layer-1-only build is not called a "lite edition".
        if (com.cognitivefirewall.android.app.AppEdition.current == com.cognitivefirewall.android.app.AppEdition.FULL) BodyText(stringResource(editionLabel(com.cognitivefirewall.android.app.AppEdition.current)))
        NoteText(stringResource(R.string.about_requires_64bit))
        when (val m = models) {
            ModelsInfo.Loading -> BodyText(stringResource(R.string.about_models, "…"))
            ModelsInfo.None -> BodyText(stringResource(R.string.about_models_none))
            is ModelsInfo.Bundle -> if (m.bundle.placeholder) BodyText(stringResource(R.string.about_models_placeholder)) else {
                BodyText(stringResource(R.string.about_models, "${m.bundle.bundle} · ${m.bundle.version}"))
                val l1 = m.bundle.layer(ModelLayer.L1)?.student ?: "—"
                val l2 = m.bundle.layer(ModelLayer.L2)?.student
                NoteText(if (l2 == null) stringResource(R.string.about_model_layer1, l1) else stringResource(R.string.about_model_layers, l1, l2))
            }
        }
        BodyText(stringResource(R.string.about_law, LawEngine.LAUNCH_LAW))
        BodyText(stringResource(R.string.about_offline))
        NoteText(stringResource(R.string.about_offline_look_up))
        NoteText(stringResource(R.string.about_preliminary))
        // The plain-language guide, above the licenses.
        SecondaryButton(onClick = onHowItDecides, modifier = AboutButton) { Text(stringResource(R.string.guide_entry_about)) }
        SecondaryButton(onClick = onLicenses, modifier = AboutButton) { Text(stringResource(R.string.about_licenses)) }
        SecondaryButton(onClick = onBack, modifier = AboutButton) { Text(stringResource(R.string.action_back)) }
    }
}

/** Settings › About › Open-source licenses: the notices in res/raw/open_source_licenses.txt. */
@Composable
internal fun LicensesScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val resources = LocalResources.current
    val notices = remember(resources) { resources.openRawResource(R.raw.open_source_licenses).bufferedReader().use { it.readText() } }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenTitle(stringResource(R.string.about_licenses))
        Text(notices, style = MaterialTheme.typography.bodySmall)
        SecondaryButton(onClick = onBack, modifier = AboutButton) { Text(stringResource(R.string.action_back)) }
    }
}
