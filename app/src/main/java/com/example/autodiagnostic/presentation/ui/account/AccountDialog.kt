package com.example.autodiagnostic.presentation.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.account.AccountApiException
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AccountDialog(app: AutoDiagnosticApplication, startRegistration: Boolean, onDismiss: () -> Unit) {
    val accounts = app.accounts
    val scope = rememberCoroutineScope()
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val registering = startRegistration
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val title = if (registering) "Создать аккаунт" else "Вход в аккаунт"

    fun submit() {
        val create = registering
        busy = true
        error = null
        scope.launch {
            try {
                val data = app.accountData(null)
                if (data.repository.getAllSessions().any { it.status == AutoDiagnosticRepository.SESSION_STATUS_RECORDING }) {
                    error = "Сначала заверши запись."
                } else {
                    accounts.signIn(username, password, create, displayName.takeIf { create })
                    onDismiss()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: AccountApiException) {
                error = when (failed.code) {
                    401 -> "Проверь логин и пароль."
                    409 -> "Этот логин уже занят."
                    422 -> "Проверь формат логина, длину пароля и имя в профиле."
                    429 -> "Слишком много попыток. Попробуй немного позже."
                    else -> "Сервер не смог обработать запрос."
                }
            } catch (_: Exception) {
                error = "Не удалось подключиться к серверу аккаунтов."
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (registering) {
                    OutlinedTextField(
                        displayName, { displayName = it }, Modifier.fillMaxWidth(), enabled = !busy,
                        label = { Text("Имя в профиле") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        supportingText = { Text(if (displayName.length > 80) "До 80 символов" else "Можно оставить пустым") },
                        isError = displayName.length > 80 || displayName.any(Char::isISOControl)
                    )
                }
                OutlinedTextField(
                    username, { username = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text("Логин") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    supportingText = if (registering) ({ Text("3–32 символа. Латиница, цифры и . _ -") }) else null
                )
                OutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text("Пароль") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = if (registering) ({ Text("От 12 символов") }) else null
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = ::submit,
                enabled = !busy && LOGIN.matches(username.trim()) && password.length in 12..128 &&
                    (!registering || displayName.length <= 80 && displayName.none(Char::isISOControl))
            ) {
                Text(when {
                    busy -> "Подождите…"
                    registering -> "Зарегистрироваться"
                    else -> "Войти в аккаунт"
                })
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Закрыть") } }
    )
}

private val LOGIN = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]{2,31}")
