package com.example.autodiagnostic.presentation.ui.account

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.account.AccountApiException
import com.example.autodiagnostic.data.account.RegistrationConsent
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.presentation.ui.components.DiagnosticButton
import com.example.autodiagnostic.presentation.ui.components.DiagnosticHero
import com.example.autodiagnostic.presentation.ui.components.DiagnosticPanel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScreen
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScroll
import com.example.autodiagnostic.presentation.ui.components.FieldShape
import com.example.autodiagnostic.presentation.ui.home.DashboardGlyph
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AccountAuthScreen(app: AutoDiagnosticApplication, registering: Boolean, onBack: () -> Unit) {
    val accounts = app.accounts
    val scope = rememberCoroutineScope()
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var consentAccepted by remember { mutableStateOf(false) }
    val consent = remember(app, registering) {
        if (registering) runCatching { RegistrationConsent.load(app.assets) }.getOrNull() else null
    }
    var openDocument by remember { mutableStateOf<RegistrationDocument?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val title = if (registering) "Создать аккаунт" else "Вход в аккаунт"

    fun submit() {
        val create = registering
        if (create && (!consentAccepted || consent == null)) return
        busy = true
        error = null
        scope.launch {
            try {
                val data = app.accountData(null)
                if (data.repository.getAllSessions().any { it.status == AutoDiagnosticRepository.SESSION_STATUS_RECORDING }) {
                    error = "Сначала заверши запись."
                } else {
                    accounts.signIn(username, password, create, displayName.takeIf { create }, consent?.version)
                    onBack()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: AccountApiException) {
                error = when {
                    failed.serverCode == "REGISTRATION_CONSENT_REQUIRED" -> "Для регистрации нужно подтвердить согласие."
                    failed.serverCode == "REGISTRATION_CONSENT_VERSION_MISMATCH" ->
                        "Версия согласия изменилась. Обнови приложение перед регистрацией."
                    failed.code == 401 -> "Проверь логин и пароль."
                    failed.code == 409 -> "Этот логин уже занят."
                    failed.code == 422 && create -> "Сервер отклонил регистрацию. Если данные верны, нужно обновить сервер."
                    failed.code == 422 -> "Проверь формат логина и длину пароля."
                    failed.code == 429 -> "Слишком много попыток. Попробуй немного позже."
                    else -> "Сервер не смог обработать запрос."
                }
            } catch (_: IOException) {
                error = "Не удалось подключиться к серверу аккаунтов."
            } catch (_: org.json.JSONException) {
                error = "Сервер аккаунтов вернул неожиданный ответ."
            } catch (_: Exception) {
                error = "Не удалось завершить вход. Попробуй ещё раз."
            } finally {
                busy = false
            }
        }
    }

    val document = openDocument
    if (document != null) {
        val closeDocument: () -> Unit = { openDocument = null }
        BackHandler(onBack = closeDocument)
        when (document) {
            RegistrationDocument.PRIVACY -> PrivacyScreen(onBack = closeDocument)
            RegistrationDocument.CONSENT -> AccountConsentScreen(checkNotNull(consent), onBack = closeDocument)
        }
        return
    }

    val goBack = { if (!busy) onBack() }
    BackHandler(onBack = goBack)
    DiagnosticScreen("Профиль", goBack) {
        DiagnosticScroll {
            DiagnosticHero(title, "Автомобили и история диагностики на твоих устройствах.", DashboardGlyph.Person)
            DiagnosticPanel {
                if (registering) {
                    OutlinedTextField(
                        displayName, { displayName = it }, Modifier.fillMaxWidth(), enabled = !busy,
                        label = { Text("Имя в профиле") }, singleLine = true, shape = FieldShape,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        supportingText = { Text(if (displayName.length > 80) "До 80 символов" else "Можно оставить пустым") },
                        isError = displayName.length > 80 || displayName.any(Char::isISOControl)
                    )
                }
                OutlinedTextField(
                    username, { username = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text("Логин") }, singleLine = true, shape = FieldShape,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    supportingText = if (registering) ({ Text("3–32 символа. Латиница, цифры и . _ -") }) else null
                )
                if (registering) {
                    TextButton(onClick = { openDocument = RegistrationDocument.PRIVACY }, enabled = !busy) {
                        Text("Политика конфиденциальности")
                    }
                    TextButton(onClick = { openDocument = RegistrationDocument.CONSENT }, enabled = !busy && consent != null) {
                        Text("Текст согласия на обработку данных")
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                            value = consentAccepted, enabled = !busy && consent != null, role = Role.Checkbox,
                            onValueChange = { consentAccepted = it }
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Checkbox(checked = consentAccepted, onCheckedChange = null, enabled = !busy && consent != null)
                        Text("Я согласен на обработку персональных данных")
                    }
                    if (consent == null) {
                        Text("Текст согласия недоступен. Обнови приложение.", color = MaterialTheme.colorScheme.error)
                    }
                }
                OutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text("Пароль") }, singleLine = true, shape = FieldShape,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = if (registering) ({ Text("От 12 символов") }) else null
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                DiagnosticButton(
                    label = when {
                        busy -> "Подождите…"
                        registering -> "Зарегистрироваться"
                        else -> "Войти в аккаунт"
                    },
                    onClick = ::submit,
                    enabled = !busy && LOGIN.matches(username.trim()) && password.length in 12..128 &&
                        (!registering || consent != null && consentAccepted && displayName.length <= 80 &&
                            displayName.none(Char::isISOControl))
                )
            }
        }
    }
}

private val LOGIN = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]{2,31}")
private enum class RegistrationDocument { PRIVACY, CONSENT }
