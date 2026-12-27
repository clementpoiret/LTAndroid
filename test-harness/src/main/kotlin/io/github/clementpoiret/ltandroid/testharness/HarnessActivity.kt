package io.github.clementpoiret.ltandroid.testharness

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** One editor family per tab. Select a tab with its button or by launching with the [EXTRA_TAB] string extra. */
class HarnessActivity : ComponentActivity() {
    private lateinit var content: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        Tab.entries.forEach { tab ->
            val button =
                Button(this).apply {
                    text = tab.name
                    contentDescription = "tab-${tab.name}"
                    setOnClickListener { show(tab) }
                }
            tabs.addView(button, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        content = FrameLayout(this)
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(tabs)
                addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                setOnApplyWindowInsetsListener { view, insets ->
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    WindowInsets.CONSUMED
                }
            }
        setContentView(root)
        show(requestedTab(intent))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(requestedTab(intent))
    }

    private fun requestedTab(intent: Intent): Tab = intent.getStringExtra(EXTRA_TAB)?.let(Tab::valueOf) ?: Tab.NATIVE

    private fun show(tab: Tab) {
        content.removeAllViews()
        content.addView(
            when (tab) {
                Tab.NATIVE -> nativeFields()
                Tab.NO_OFFSET -> field(NoOffsetEditText(this), "no-offset", PROSE)
                Tab.COMPOSE -> composeField()
                Tab.WEB -> webEditor()
            },
        )
    }

    private fun nativeFields(): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(field(EditText(context), "native-prose", PROSE))
            addView(
                field(
                    EditText(context),
                    "native-password",
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                ),
            )
            addView(field(EditText(context), "native-number", InputType.TYPE_CLASS_NUMBER))
            addView(
                field(EditText(context), "native-incognito", PROSE).apply {
                    imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                },
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                addView(
                    field(EditText(context), "native-data-sensitive", PROSE).apply {
                        setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
                    },
                )
            }
        }

    private fun field(
        editText: EditText,
        description: String,
        type: Int,
    ): EditText =
        editText.apply {
            inputType = type
            hint = description
            contentDescription = description
        }

    private fun composeField(): View =
        ComposeView(this).apply {
            setContent {
                var text by remember { mutableStateOf("") }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .border(1.dp, Color.Gray)
                            .padding(8.dp)
                            .semantics { contentDescription = "compose-prose" },
                )
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    private fun webEditor(): View =
        WebView(this).apply {
            settings.javaScriptEnabled = true
            loadUrl("file:///android_asset/editor_harness.html")
        }

    private enum class Tab { NATIVE, NO_OFFSET, COMPOSE, WEB }

    private companion object {
        const val EXTRA_TAB = "tab"
        const val PROSE =
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }
}
