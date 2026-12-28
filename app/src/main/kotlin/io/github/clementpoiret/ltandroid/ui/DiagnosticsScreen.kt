package io.github.clementpoiret.ltandroid.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.webkit.WebView
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.BuildConfig
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.ServiceReadiness
import io.github.clementpoiret.ltandroid.diagnostics.DiagnosticsSnapshotDto
import io.github.clementpoiret.ltandroid.diagnostics.TraceEventDto
import io.github.clementpoiret.ltandroid.policy.GateVerdict
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.DateFormat
import java.util.Date

private val reportJson = Json { prettyPrint = true }

@Composable
fun DiagnosticsScreen(
    container: AppContainer,
    actions: UserActions,
    onOpenBackend: () -> Unit,
    onOpenApps: () -> Unit,
    onRunSetup: () -> Unit,
) {
    val context = LocalContext.current
    val session by container.sessionController.diagnostics.collectAsState()
    val service by container.serviceState.collectAsState()
    val readiness by container.readinessChanges.collectAsState(container.readiness())
    val snapshot = remember(session, service) { container.diagnosticsDumper.snapshot() }
    var report by remember { mutableStateOf<String?>(null) }

    CenteredContent {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item { StatusNotices(readiness, container, actions, onOpenBackend, onOpenApps) }
            item {
                Topic(R.string.diagnostics_last_field) {
                    BodyText(verdictText(session.lastGateVerdict))
                }
            }
            item {
                Topic(R.string.diagnostics_service_controls) {
                    BodyText(stringResource(R.string.diagnostics_banking))
                    // While the service is off, the notice at the top already offers this.
                    if (readiness != ServiceReadiness.SERVICE_OFF) AccessibilitySettingsButton(actions)
                    OutlinedButton(onClick = onRunSetup) { Text(stringResource(R.string.diagnostics_run_setup)) }
                }
            }
            item {
                Topic(R.string.diagnostics_last_exit) { BodyText(exitText(snapshot.lastProcessExitReason)) }
            }
            item {
                Topic(R.string.diagnostics_share) {
                    BodyText(stringResource(R.string.diagnostics_share_text))
                    OutlinedButton(
                        onClick = { report = createReport(context, container.diagnosticsDumper.snapshot()) },
                    ) { Text(stringResource(R.string.diagnostics_preview)) }
                }
            }
            item {
                Topic(R.string.diagnostics_activity) {
                    BodyText(stringResource(R.string.diagnostics_activity_text))
                    if (snapshot.recentTraces.isEmpty()) BodyText(stringResource(R.string.diagnostics_activity_empty))
                }
            }
            items(snapshot.recentTraces.asReversed()) { TraceRow(it) }
        }
    }

    report?.let { text ->
        ReportDialog(
            report = text,
            onShare = {
                report = null
                shareReport(context, text)
            },
            onDismiss = { report = null },
        )
    }
}

@Composable
private fun Topic(
    @StringRes title: Int,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(title))
        content()
    }
}

@Composable
private fun StatusNotices(
    readiness: ServiceReadiness,
    container: AppContainer,
    actions: UserActions,
    onOpenBackend: () -> Unit,
    onOpenApps: () -> Unit,
) {
    val crashCircuitOpen by container.crashCircuitOpen.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (crashCircuitOpen) {
            StatusNotice(
                NoticeKind.ERROR,
                R.string.status_crash_guard,
                stringResource(R.string.status_crash_guard_text),
                R.string.status_restart,
            ) { actions.save { container.acknowledgeCrashCircuit() } }
        }
        // An empty child would still get a gap of its own.
        if (readiness != ServiceReadiness.CRASH_GUARD) {
            AnimatedContent(
                readiness,
                transitionSpec = { fadeIn(tween(150, delayMillis = 75)) togetherWith fadeOut(tween(75)) },
            ) { shown ->
                ReadinessNotice(shown, container, actions, onOpenBackend, onOpenApps)
            }
        }
    }
}

@Composable
private fun ReadinessNotice(
    readiness: ServiceReadiness,
    container: AppContainer,
    actions: UserActions,
    onOpenBackend: () -> Unit,
    onOpenApps: () -> Unit,
) {
    val context = LocalContext.current
    when (readiness) {
        ServiceReadiness.CRASH_GUARD -> Unit
        ServiceReadiness.SETUP_REQUIRED ->
            StatusNotice(
                NoticeKind.WARNING,
                R.string.status_setup,
                stringResource(R.string.status_setup_text),
                R.string.status_open_backend,
                onOpenBackend,
            )
        ServiceReadiness.SERVICE_OFF ->
            StatusNotice(
                NoticeKind.WARNING,
                R.string.status_service_off,
                stringResource(
                    R.string.status_service_off_text,
                    stringResource(R.string.accessibility_service_label),
                    stringResource(R.string.process_text_label),
                ),
                R.string.ui_open_accessibility_settings,
            ) { actions.openAccessibilitySettings(context) }
        ServiceReadiness.PAUSED ->
            StatusNotice(
                NoticeKind.WARNING,
                R.string.status_paused,
                stringResource(R.string.status_paused_text),
                R.string.status_resume,
            ) { actions.save { container.settings.setGloballyPaused(false) } }
        ServiceReadiness.NO_APPS_ALLOWED ->
            StatusNotice(
                NoticeKind.WARNING,
                R.string.status_no_apps,
                stringResource(R.string.status_no_apps_text),
                R.string.status_choose_apps,
                onOpenApps,
            )
        ServiceReadiness.ACTIVE -> {
            val allowed = container.policyConfig().run { allowlistedPackages - securityPackages.alwaysSkipped }.size
            StatusNotice(
                NoticeKind.SUCCESS,
                R.string.status_active,
                pluralStringResource(R.plurals.status_active_text, allowed, allowed),
                R.string.status_pause,
            ) { actions.save { container.settings.setGloballyPaused(true) } }
        }
    }
}

@Composable
private fun StatusNotice(
    kind: NoticeKind,
    @StringRes title: Int,
    text: String,
    @StringRes buttonLabel: Int,
    onClick: () -> Unit,
) {
    Notice(kind, stringResource(title), text) {
        Button(onClick, Modifier.padding(top = 8.dp)) { Text(stringResource(buttonLabel)) }
    }
}

@Composable
private fun verdictText(verdict: GateVerdict?): String =
    when (verdict) {
        null -> stringResource(R.string.verdict_none)
        GateVerdict.ALLOWED -> stringResource(R.string.verdict_allowed)
        GateVerdict.DENIED_UNCONFIGURED -> stringResource(R.string.verdict_unconfigured)
        GateVerdict.DENIED_CRASH_CIRCUIT_OPEN -> stringResource(R.string.verdict_crash_guard)
        GateVerdict.DENIED_PAUSED -> stringResource(R.string.verdict_paused)
        GateVerdict.DENIED_SECURITY_PACKAGE -> stringResource(R.string.verdict_security)
        GateVerdict.DENIED_NOT_ALLOWLISTED -> stringResource(R.string.verdict_not_allowed)
        GateVerdict.DENIED_NOT_EDITABLE -> stringResource(R.string.verdict_not_editable)
        GateVerdict.DENIED_SENSITIVE_INPUT_TYPE -> stringResource(R.string.verdict_sensitive_type)
        GateVerdict.DENIED_INCOGNITO_IME_FLAG ->
            stringResource(R.string.verdict_incognito, stringResource(R.string.process_text_label))
        GateVerdict.DENIED_NODE_SENSITIVE -> stringResource(R.string.verdict_node_sensitive)
    }

/** [reason] is the name of one of Android's `ApplicationExitInfo` reasons. */
@Composable
private fun exitText(reason: String?): String =
    when (reason) {
        null -> stringResource(R.string.exit_none)
        "CRASH", "CRASH_NATIVE", "INITIALIZATION_FAILURE" -> stringResource(R.string.exit_crash)
        "ANR" -> stringResource(R.string.exit_not_responding)
        "LOW_MEMORY" -> stringResource(R.string.exit_low_memory)
        "EXCESSIVE_RESOURCE_USAGE" -> stringResource(R.string.exit_resources)
        "USER_REQUESTED", "USER_STOPPED" -> stringResource(R.string.exit_user)
        "PACKAGE_UPDATED", "PACKAGE_STATE_CHANGE" -> stringResource(R.string.exit_updated)
        "PERMISSION_CHANGE" -> stringResource(R.string.exit_permission)
        else -> stringResource(R.string.exit_other, readableCode(reason))
    }

/** Turns a code such as `CHECK_FINISHED` into "Check finished". */
private fun readableCode(code: String): String = code.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
private fun TraceRow(event: TraceEventDto) {
    val length = event.utf16Length
    val details =
        listOfNotNull(
            traceSource(event.packageOrSentinel),
            if (length > 0) pluralStringResource(R.plurals.checking_characters, length, length) else null,
            event.httpStatus?.let { stringResource(R.string.diagnostics_http, it) },
            event.editOutcome?.let(::readableCode),
        )
    Column(Modifier.fillMaxWidth()) {
        Text(
            "${traceTime(event.timestampMs)} · ${readableCode(event.reasonCode)}",
            style = MaterialTheme.typography.bodyMedium,
        )
        BodyText(details.joinToString(" · "))
    }
}

/** Events are stamped with the time since the phone started, which is not affected by changes of the clock. */
private fun traceTime(elapsedMs: Long): String {
    val wallClock = System.currentTimeMillis() - SystemClock.elapsedRealtime() + elapsedMs
    return DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(wallClock))
}

@Composable
private fun traceSource(packageOrSentinel: String): String =
    when (packageOrSentinel) {
        "<non-allowlisted>" -> stringResource(R.string.activity_other_app)
        "<security-pkg>" -> stringResource(R.string.activity_security_app)
        "<incognito>" -> stringResource(R.string.activity_private_field)
        "<sensitive-field>" -> stringResource(R.string.activity_sensitive_field)
        "<denied-state>" -> stringResource(R.string.activity_not_checking)
        else -> packageOrSentinel
    }

@Composable
private fun ReportDialog(
    report: String,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.diagnostics_preview_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(R.string.diagnostics_preview_text))
                SelectionContainer {
                    Text(report, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onShare) { Text(stringResource(R.string.diagnostics_preview_share)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) } },
    )
}

private fun createReport(
    context: Context,
    snapshot: DiagnosticsSnapshotDto,
): String {
    val unknown = context.getString(R.string.diagnostics_report_unknown)
    val keyboard = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
    return context.getString(
        R.string.diagnostics_report,
        BuildConfig.VERSION_NAME,
        Build.VERSION.SDK_INT,
        Build.MANUFACTURER,
        Build.MODEL,
        WebView.getCurrentWebViewPackage()?.versionName ?: unknown,
        keyboard?.substringBefore('/')?.ifEmpty { null } ?: unknown,
        reportJson.encodeToString(snapshot),
    )
}

private fun shareReport(
    context: Context,
    report: String,
) {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.diagnostics_report_subject))
            .putExtra(Intent.EXTRA_TEXT, report)
    context.startActivity(Intent.createChooser(send, null))
}
