package io.github.clementpoiret.ltandroid.ui

import android.view.inputmethod.EditorInfo
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.ConnectionProbeResult
import io.github.clementpoiret.ltandroid.session.CredentialState
import io.github.clementpoiret.ltandroid.session.ProbeFailureKind
import io.github.clementpoiret.ltandroid.transport.UrlNormalizer
import kotlinx.coroutines.flow.combine
import java.io.IOException

enum class BackendChoice { PREMIUM, SELF_HOSTED }

/** What is typed into the form. Kept in memory only: it survives a rotation but never reaches saved instance state. */
data class BackendFields(
    val choice: BackendChoice? = null,
    val premiumUser: String = "",
    val premiumKey: String = "",
    val url: String = "",
    val authType: AuthType = AuthType.NONE,
    val basicUser: String = "",
    val basicPassword: String = "",
    val bearerToken: String = "",
    val headerName: String = "",
    val headerValue: String = "",
) {
    /** Null while nothing is chosen or the address is not valid. */
    fun profile(): BackendProfile? =
        when (choice) {
            null -> null
            BackendChoice.PREMIUM -> BackendProfile.PremiumCloud
            BackendChoice.SELF_HOSTED ->
                try {
                    BackendProfile.SelfHosted(UrlNormalizer.normalizeBaseUrl(url), authType)
                } catch (_: IllegalArgumentException) {
                    // [urlError] explains the problem next to the field.
                    null
                }
        }

    @StringRes
    fun urlError(): Int? =
        when {
            choice != BackendChoice.SELF_HOSTED || profile() != null -> null
            url.isBlank() -> R.string.backend_required
            '@' in url -> R.string.backend_url_user_info
            '?' in url || '#' in url -> R.string.backend_url_query
            else -> R.string.backend_url_invalid
        }

    fun credentials(): BackendCredentials =
        when (choice) {
            null -> BackendCredentials.None
            BackendChoice.PREMIUM -> BackendCredentials.PremiumKey(premiumUser.trim(), premiumKey.trim())
            BackendChoice.SELF_HOSTED ->
                when (authType) {
                    AuthType.NONE -> BackendCredentials.None
                    AuthType.BASIC -> BackendCredentials.BasicAuth(basicUser.trim(), basicPassword)
                    AuthType.BEARER -> BackendCredentials.BearerToken(bearerToken.trim())
                    AuthType.CUSTOM_HEADER -> BackendCredentials.CustomHeader(headerName.trim(), headerValue.trim())
                }
        }

    internal fun credentialInputs(): List<CredentialInput> =
        when (choice) {
            null -> emptyList()
            BackendChoice.PREMIUM ->
                listOf(
                    CredentialInput(R.string.backend_premium_user, premiumUser, requiredError(premiumUser)) {
                        copy(premiumUser = it)
                    },
                    CredentialInput(
                        label = R.string.backend_premium_key,
                        value = premiumKey,
                        error = requiredError(premiumKey),
                        secret = true,
                    ) { copy(premiumKey = it) },
                )
            BackendChoice.SELF_HOSTED -> serverCredentialInputs()
        }

    private fun serverCredentialInputs(): List<CredentialInput> =
        when (authType) {
            AuthType.NONE -> emptyList()
            AuthType.BASIC ->
                listOf(
                    CredentialInput(R.string.backend_basic_user, basicUser, requiredError(basicUser)) {
                        copy(basicUser = it)
                    },
                    CredentialInput(
                        R.string.backend_basic_password,
                        basicPassword,
                        requiredError(basicPassword),
                        secret = true,
                    ) { copy(basicPassword = it) },
                )
            AuthType.BEARER ->
                listOf(
                    CredentialInput(
                        R.string.backend_bearer_token,
                        bearerToken,
                        headerValueError(bearerToken),
                        secret = true,
                    ) { copy(bearerToken = it) },
                )
            AuthType.CUSTOM_HEADER ->
                listOf(
                    CredentialInput(R.string.backend_header_name, headerName, headerNameError(headerName)) {
                        copy(headerName = it)
                    },
                    CredentialInput(
                        R.string.backend_header_value,
                        headerValue,
                        headerValueError(headerValue),
                        secret = true,
                    ) { copy(headerValue = it) },
                )
        }

    companion object {
        /** The form for a stored backend, whose credentials are never read back. */
        fun of(profile: BackendProfile): BackendFields =
            when (profile) {
                BackendProfile.Unconfigured -> BackendFields()
                BackendProfile.PremiumCloud -> BackendFields(BackendChoice.PREMIUM)
                is BackendProfile.SelfHosted ->
                    BackendFields(BackendChoice.SELF_HOSTED, url = profile.baseUrl, authType = profile.authType)
            }
    }
}

internal class CredentialInput(
    @StringRes val label: Int,
    val value: String,
    @StringRes val error: Int?,
    val secret: Boolean = false,
    val edit: BackendFields.(String) -> BackendFields,
)

private fun requiredError(value: String): Int? = if (value.isBlank()) R.string.backend_required else null

// A header that HTTP cannot carry would otherwise be reported as a refused sign-in by every later check.
private fun headerNameError(value: String): Int? =
    requiredError(value)
        ?: R.string.backend_header_name_invalid.takeIf { value.trim().any { it !in '!'..'~' || it == ':' } }

private fun headerValueError(value: String): Int? =
    requiredError(value) ?: R.string.backend_header_value_invalid.takeIf { value.trim().any { it !in ' '..'~' } }

data class SavedBackend(
    val profile: BackendProfile = BackendProfile.Unconfigured,
    val credentialState: CredentialState = CredentialState.MISSING,
)

class BackendFormState(
    private val container: AppContainer,
    private val actions: UserActions,
) {
    var fields by mutableStateOf(BackendFields())
        private set
    var saved by mutableStateOf(SavedBackend())
        private set
    var showErrors by mutableStateOf(false)
        private set
    var testing by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    private var lastProbe by mutableStateOf<Pair<BackendFields, ConnectionProbeResult>?>(null)

    /** Null as soon as anything differs from what was tested. */
    val probeResult: ConnectionProbeResult?
        get() = lastProbe?.takeIf { it.first == fields }?.second

    /** The form describes the backend in use, and leaves its stored credentials alone. */
    val isUnchanged: Boolean
        get() =
            saved.credentialState == CredentialState.LOADED &&
                fields.profile() == saved.profile &&
                fields.credentialInputs().all { it.value.isEmpty() }

    init {
        actions.launch {
            // Waits for the stored backend, so that the form never starts out from the empty default.
            container.backendConfig.activeProfile()
            val config = container.backendConfig
            combine(config.observeActiveProfile(), config.observeCredentialState(), ::SavedBackend).collect {
                if (it.profile != saved.profile) fields = BackendFields.of(it.profile)
                saved = it
            }
        }
    }

    fun edit(changed: BackendFields) {
        if (changed.choice != fields.choice || changed.authType != fields.authType) showErrors = false
        fields = changed
    }

    fun test() {
        val useStored = isUnchanged
        val tested = fields
        val profile = validProfile() ?: return
        testing = true
        actions.launch {
            val credentials = if (useStored) container.backendConfig.activeCredentials() else tested.credentials()
            lastProbe = tested to container.gateway.testConnection(profile, credentials)
            testing = false
        }
    }

    fun save(onSaved: () -> Unit) {
        if (isUnchanged) return onSaved()
        val profile = validProfile() ?: return
        saving = true
        actions.launch {
            try {
                container.backendConfig.updateBackend(profile, fields.credentials())
                fields = BackendFields.of(profile)
                onSaved()
            } catch (_: IllegalArgumentException) {
                actions.show(R.string.backend_save_rejected)
            } catch (_: IOException) {
                actions.show(R.string.ui_error_saving)
            } finally {
                saving = false
            }
        }
    }

    private fun validProfile(): BackendProfile? {
        val profile = fields.profile()
        val valid = profile != null && (isUnchanged || fields.credentialInputs().all { it.error == null })
        showErrors = !valid
        // The field to correct may be scrolled out of sight.
        if (!valid) actions.show(R.string.backend_incomplete)
        return profile.takeIf { valid }
    }
}

@Composable
fun BackendSettingsScreen(
    form: BackendFormState,
    actions: UserActions,
) {
    ScrollingContent {
        SavedBackendNotice(form.saved)
        BackendForm(form) {
            Button(
                onClick = { form.save { actions.show(R.string.backend_saved) } },
                enabled = !form.saving && !form.isUnchanged,
            ) {
                Text(stringResource(R.string.ui_save))
            }
        }
    }
}

@Composable
fun SavedBackendNotice(saved: SavedBackend) {
    val profile = saved.profile
    when {
        profile == BackendProfile.Unconfigured ->
            Notice(
                NoticeKind.INFO,
                stringResource(R.string.backend_unconfigured_title),
                stringResource(R.string.backend_unconfigured_text),
            )
        saved.credentialState == CredentialState.CORRUPTED_REQUIRES_REENTRY ->
            Notice(
                NoticeKind.ERROR,
                stringResource(R.string.backend_unreadable_title),
                stringResource(R.string.backend_unreadable_text),
            )
        saved.credentialState == CredentialState.MISSING ->
            Notice(
                NoticeKind.ERROR,
                stringResource(R.string.backend_missing_title),
                stringResource(R.string.backend_missing_text),
            )
        profile is BackendProfile.SelfHosted ->
            Notice(
                NoticeKind.SUCCESS,
                stringResource(R.string.backend_ready_self_hosted),
                if (profile.authType == AuthType.NONE) {
                    stringResource(R.string.backend_ready_text_open, profile.baseUrl)
                } else {
                    stringResource(R.string.backend_ready_text)
                },
            )
        else ->
            Notice(
                NoticeKind.SUCCESS,
                stringResource(R.string.backend_ready_premium),
                stringResource(R.string.backend_ready_text),
            )
    }
}

/** Everything needed to describe and test a backend. [saveButton] sits next to the test button. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun BackendForm(
    form: BackendFormState,
    saveButton: @Composable () -> Unit = {},
) {
    val fields = form.fields
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BackendChoices(form)
        InterceptPlatformTextInput(withoutKeyboardLearning) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (fields.choice) {
                    null -> Unit
                    BackendChoice.PREMIUM -> BodyText(stringResource(R.string.backend_premium_help))
                    BackendChoice.SELF_HOSTED -> ServerFields(form)
                }
                CredentialFields(form)
            }
        }
        if (fields.choice != null) {
            BodyText(stringResource(R.string.backend_test_hint))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = form::test, enabled = !form.testing) {
                    Text(stringResource(if (form.testing) R.string.backend_testing else R.string.backend_test))
                }
                saveButton()
            }
            ProbeResult(form)
        }
    }
}

/** Asks the keyboard not to learn from addresses, user names and header names, which are no password fields. */
@OptIn(ExperimentalComposeUiApi::class)
private val withoutKeyboardLearning =
    PlatformTextInputInterceptor { request, nextHandler ->
        nextHandler.startInputMethod(
            PlatformTextInputMethodRequest { editorInfo ->
                request.createInputConnection(editorInfo).also {
                    editorInfo.imeOptions = editorInfo.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
            },
        )
    }

@Composable
private fun BackendChoices(form: BackendFormState) {
    val fields = form.fields
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroup(
            title = stringResource(R.string.backend_choice),
            modifier = Modifier.selectableGroup(),
            rows =
                listOf(
                    {
                        RadioRow(
                            title = stringResource(R.string.backend_premium),
                            text = stringResource(R.string.backend_premium_text),
                            selected = fields.choice == BackendChoice.PREMIUM,
                            onSelect = { form.edit(fields.copy(choice = BackendChoice.PREMIUM)) },
                        )
                    },
                    {
                        RadioRow(
                            title = stringResource(R.string.backend_self_hosted),
                            text = stringResource(R.string.backend_self_hosted_text),
                            selected = fields.choice == BackendChoice.SELF_HOSTED,
                            onSelect = { form.edit(fields.copy(choice = BackendChoice.SELF_HOSTED)) },
                        )
                    },
                ),
        )
        if (form.showErrors && fields.choice == null) {
            Text(
                stringResource(R.string.backend_choice_missing),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun ServerFields(form: BackendFormState) {
    val fields = form.fields
    val urlError = fields.urlError()?.takeIf { form.showErrors }
    OutlinedTextField(
        value = fields.url,
        onValueChange = { form.edit(fields.copy(url = it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.backend_url)) },
        supportingText = { Text(stringResource(urlError ?: R.string.backend_url_example)) },
        isError = urlError != null,
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
    )
    if (fields.url.trim().startsWith("http://", ignoreCase = true)) {
        Notice(
            NoticeKind.WARNING,
            stringResource(R.string.backend_http_title),
            stringResource(R.string.backend_http_text),
        )
    }
    SettingsGroup(
        title = stringResource(R.string.backend_auth),
        modifier = Modifier.selectableGroup(),
        rows =
            AuthType.entries.map { authType ->
                {
                    RadioRow(
                        title = stringResource(authType.label()),
                        selected = fields.authType == authType,
                        onSelect = { form.edit(fields.copy(authType = authType)) },
                    )
                }
            },
    )
}

@StringRes
private fun AuthType.label(): Int =
    when (this) {
        AuthType.NONE -> R.string.backend_auth_none
        AuthType.BASIC -> R.string.backend_auth_basic
        AuthType.BEARER -> R.string.backend_auth_bearer
        AuthType.CUSTOM_HEADER -> R.string.backend_auth_header
    }

@Composable
private fun CredentialFields(form: BackendFormState) {
    val inputs = form.fields.credentialInputs()
    if (form.isUnchanged && inputs.isNotEmpty()) BodyText(stringResource(R.string.backend_saved_hint))
    inputs.forEachIndexed { index, input ->
        CredentialTextField(
            input = input,
            error = input.error.takeIf { form.showErrors && !form.isUnchanged },
            imeAction = if (index == inputs.lastIndex) ImeAction.Done else ImeAction.Next,
            onValueChange = { form.edit(input.edit(form.fields, it)) },
        )
    }
}

@Composable
private fun CredentialTextField(
    input: CredentialInput,
    @StringRes error: Int?,
    imeAction: ImeAction,
    onValueChange: (String) -> Unit,
) {
    var revealed by remember(input.label) { mutableStateOf(false) }
    val label = stringResource(input.label)
    OutlinedTextField(
        value = input.value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        supportingText = error?.let { { Text(stringResource(it)) } },
        isError = error != null,
        trailingIcon =
            if (input.secret) {
                {
                    IconButton(onClick = { revealed = !revealed }) {
                        Icon(
                            if (revealed) AppIcons.VisibilityOff else AppIcons.Visibility,
                            stringResource(
                                if (revealed) R.string.backend_hide_secret else R.string.backend_show_secret,
                                label,
                            ),
                        )
                    }
                }
            } else {
                null
            },
        visualTransformation =
            if (input.secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = if (input.secret) KeyboardType.Password else KeyboardType.Email,
                imeAction = imeAction,
            ),
    )
}

@Composable
private fun ProbeResult(form: BackendFormState) {
    val result = form.probeResult
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(result) {
        if (result != null) requester.bringIntoView()
    }
    Column(Modifier.bringIntoViewRequester(requester).semantics { liveRegion = LiveRegionMode.Polite }) {
        if (result != null) ProbeNotice(result, form.fields.choice, unsaved = !form.isUnchanged)
    }
}

@Composable
private fun ProbeNotice(
    result: ConnectionProbeResult,
    choice: BackendChoice?,
    unsaved: Boolean,
) {
    val failure = result.failureKind
    if (failure == null) {
        val version = result.serverVersion
        val answer =
            if (version == null) {
                stringResource(R.string.probe_ok_text_no_version, result.rttMs)
            } else {
                stringResource(R.string.probe_ok_text, version, result.rttMs)
            }
        val text = if (unsaved) "$answer ${stringResource(R.string.probe_ok_unsaved)}" else answer
        Notice(NoticeKind.SUCCESS, stringResource(R.string.probe_ok), text)
    } else {
        val explanation = stringResource(failure.explanation(result.httpStatus, choice == BackendChoice.PREMIUM))
        val status = result.httpStatus?.let { stringResource(R.string.probe_status, it) }
        Notice(
            NoticeKind.ERROR,
            stringResource(failure.title()),
            listOfNotNull(explanation, status).joinToString("\n"),
        )
    }
}

@StringRes
private fun ProbeFailureKind.title(): Int =
    when (this) {
        ProbeFailureKind.DNS -> R.string.probe_dns
        ProbeFailureKind.TIMEOUT_OR_VPN -> R.string.probe_timeout
        ProbeFailureKind.TLS_OR_CA -> R.string.probe_tls
        ProbeFailureKind.REDIRECT_BLOCKED -> R.string.probe_redirect
        ProbeFailureKind.AUTH_FAILED -> R.string.probe_auth
        ProbeFailureKind.HTTP_ERROR -> R.string.probe_http
        ProbeFailureKind.MALFORMED_BODY -> R.string.probe_body
    }

@StringRes
private fun ProbeFailureKind.explanation(
    httpStatus: Int?,
    premium: Boolean,
): Int =
    when (this) {
        ProbeFailureKind.DNS -> R.string.probe_dns_text
        ProbeFailureKind.TIMEOUT_OR_VPN ->
            if (premium) R.string.probe_timeout_text_premium else R.string.probe_timeout_text
        ProbeFailureKind.TLS_OR_CA -> if (premium) R.string.probe_tls_text_premium else R.string.probe_tls_text
        ProbeFailureKind.REDIRECT_BLOCKED -> R.string.probe_redirect_text
        ProbeFailureKind.AUTH_FAILED -> if (premium) R.string.probe_auth_text_premium else R.string.probe_auth_text
        ProbeFailureKind.HTTP_ERROR ->
            when (httpStatus) {
                404 -> R.string.probe_http_not_found_text
                429 -> R.string.probe_http_limit_text
                else -> R.string.probe_http_text
            }
        ProbeFailureKind.MALFORMED_BODY -> R.string.probe_body_text
    }
