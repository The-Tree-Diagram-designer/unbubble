package com.cognitivefirewall.android

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cognitivefirewall.android.platform.manual.UriImageRef
import com.cognitivefirewall.android.platform.search.LookUpOpener
import com.cognitivefirewall.android.ui.CfViewModels
import com.cognitivefirewall.android.ui.manual.ManualAnalysisScreen
import com.cognitivefirewall.android.ui.manual.ManualAnalysisViewModel
import com.cognitivefirewall.android.ui.reminder.LookUpLauncher
import com.cognitivefirewall.android.ui.reminder.ReminderViewModel
import com.cognitivefirewall.android.ui.reminder.lookUpSearch
import com.cognitivefirewall.android.ui.theme.CfTheme

/**
 * Exported Share-sheet target (ACTION_SEND text/plain and image/ *). Any app can send here, so the
 * payload is untrusted and only PRE-FILLS "Analyze This Content": nothing is read (no OCR), analyzed or
 * stored until the user taps "Check on this phone". It never touches the protection session or OS
 * consent. The payload is kept in the ViewModel (memory only) and scrubbed from the Activity intent.
 * UNVERIFIED on a device: delivery of Uri read grants from every sharing app.
 */
class ShareAnalyzeActivity : ComponentActivity() {
    private val graph get() = (application as CfApplication).graph

    private val provider: ViewModelProvider by lazy { ViewModelProvider(this, CfViewModels.factory(graph)) }

    private val vm: ManualAnalysisViewModel by lazy { provider[ManualAnalysisViewModel::class.java] }

    /** The search engine choice and its picker for "Look it up" on a needs-trace item. */
    private val reminderVm: ReminderViewModel by lazy { provider[ReminderViewModel::class.java] }

    private val lookUpOpener by lazy { LookUpOpener(this) }

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.onImageChosen(UriImageRef(uri), shared = false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A recreated Activity keeps its ViewModel; only a fresh launch reads the share payload.
        if (savedInstanceState == null) acceptShare(intent)
        setContent {
            CfTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                val reminderState by reminderVm.state.collectAsStateWithLifecycle()
                // "Look it up" opens only on the user's tap, in the user's own browser (platform/search LookUpOpener).
                val lookUp = LookUpLauncher { engine, terms, ephemeral -> lookUpOpener.open(this@ShareAnalyzeActivity, engine, terms, ephemeral) }
                // Same as MainActivity / CfApp: the themed surface fills the window behind the (edge-to-edge) system bars and only
                // the content is inset. Insetting the Surface itself left the window background (light theme, white) under the
                // bars, so in dark mode the light bar icons sat on white strips.
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        ManualAnalysisScreen(
                            vm, state, onChooseImage = ::chooseImage, onDone = ::finish,
                            search = lookUpSearch(reminderVm, reminderState, lookUp),
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptShare(intent)
    }

    private fun acceptShare(incoming: Intent?) {
        val intent = incoming ?: return
        if (intent.action != Intent.ACTION_SEND) return
        val type = intent.type.orEmpty()
        when {
            type.startsWith("image/") -> {
                val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (uri != null && uri.scheme == ContentResolver.SCHEME_CONTENT) vm.onImageChosen(UriImageRef(uri), shared = true)
            }
            type.startsWith("text/") -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                if (!text.isNullOrBlank()) vm.onSharedText(text)
            }
        }
        // Drop the payload from the Activity's own copy of the intent (the ViewModel holds it in memory).
        setIntent(Intent(intent).apply {
            removeExtra(Intent.EXTRA_TEXT)
            removeExtra(Intent.EXTRA_STREAM)
        })
    }

    private fun chooseImage() {
        try {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: android.content.ActivityNotFoundException) {
            // No picker: the shared item and the paste box remain available.
        }
    }
}
