package io.github.clementpoiret.ltandroid.processtext

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.clementpoiret.ltandroid.LTAndroidApplication
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.overlay.CorrectionCardActions
import io.github.clementpoiret.ltandroid.ui.LTAndroidTheme
import io.github.clementpoiret.ltandroid.ui.MainActivity

/** Checks the text selected in another app, whether or not the accessibility service runs. Closing it is a cancel. */
class ProcessTextActivity : ComponentActivity() {
    private val selectedText get() = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
    private val readOnly get() = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)

    private val viewModel: ProcessTextViewModel by viewModels {
        viewModelFactory {
            initializer {
                ProcessTextViewModel((application as LTAndroidApplication).container, selectedText.orEmpty())
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (selectedText.isNullOrBlank()) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            LTAndroidTheme {
                ProcessTextSheet(
                    viewModel = viewModel,
                    cardActions = cardActions,
                    readOnly = readOnly,
                    onAccept = ::accept,
                    onOpenApp = ::openApp,
                    onClose = ::finish,
                )
            }
        }
    }

    private fun accept() {
        if (readOnly) {
            copy(viewModel.draftText)
        } else {
            setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, viewModel.draftText))
        }
        finish()
    }

    private fun copy(text: String) {
        val clip = ClipData.newPlainText(getString(R.string.process_text_clip_label), text)
        // The system previews copied text on screen, where a screenshot would catch what this window protects.
        clip.description.extras =
            PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    /** In a task of its own, so that this sheet still waits above the app the text comes from. */
    private fun openApp() {
        startActivity(MainActivity.backendIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private val cardActions =
        object : CorrectionCardActions {
            override fun onApply(
                matchId: String,
                replacement: String,
            ) = viewModel.applyReplacement(matchId, replacement)

            override fun onCopy(text: String) = copy(text)

            override fun onUndo() = viewModel.undoReplacement()

            override fun onIgnoreOnce(matchId: String) = viewModel.ignoreOnce(matchId)

            override fun onAddToDictionary(matchId: String) = viewModel.addToDictionary(matchId)

            override fun onDisableRule(matchId: String) = viewModel.disableRule(matchId)

            override fun onSelectLanguage(tag: String) = viewModel.selectLanguage(tag)

            // The card offers this only for an app it can edit in, and none is given to it here.
            override fun onForceReadOnlyChange(enabled: Boolean) = Unit

            override fun onClose() = finish()
        }
}
