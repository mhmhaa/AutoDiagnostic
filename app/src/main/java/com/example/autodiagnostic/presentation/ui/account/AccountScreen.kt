package com.example.autodiagnostic.presentation.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.account.AccountSession
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.presentation.ui.cars.VehicleIllustration
import com.example.autodiagnostic.presentation.ui.components.DiagnosticButton
import com.example.autodiagnostic.presentation.ui.components.DiagnosticDetail
import com.example.autodiagnostic.presentation.ui.components.DiagnosticHero
import com.example.autodiagnostic.presentation.ui.components.DiagnosticPanel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScreen
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScroll
import com.example.autodiagnostic.presentation.ui.components.DiagnosticTitle
import com.example.autodiagnostic.presentation.ui.components.FieldShape
import com.example.autodiagnostic.presentation.ui.components.PanelShape
import com.example.autodiagnostic.presentation.ui.components.diagnosticTime
import com.example.autodiagnostic.presentation.ui.home.DashboardGlyph
import com.example.autodiagnostic.presentation.ui.home.DashboardIcon
import com.example.autodiagnostic.presentation.ui.result.DiagnosticIllustration
import com.example.autodiagnostic.presentation.ui.result.diagnosticSymbol
import com.example.autodiagnostic.presentation.viewmodel.SessionsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AccountScreen(
    app: AutoDiagnosticApplication,
    onBack: () -> Unit,
    onAddCar: () -> Unit,
    onOpenCar: (String) -> Unit,
    onOpenCars: () -> Unit,
    onOpenSession: (String) -> Unit,
    onOpenHistory: () -> Unit
) {
    val account by app.accounts.session.collectAsStateWithLifecycle()
    var authAction by remember { mutableStateOf<Boolean?>(null) }
    val register = authAction
    if (account == null && register != null) {
        AccountAuthScreen(app, register) { authAction = null }
        return
    }

    DiagnosticScreen("Профиль", onBack) {
        DiagnosticScroll {
            val active = account
            if (active == null) {
                DiagnosticHero("Гостевой режим", "Войди, чтобы видеть свои автомобили и историю на разных устройствах.", DashboardGlyph.Person)
                DiagnosticPanel {
                    if (app.accounts.api.configured) {
                        DiagnosticButton("Войти", { authAction = false })
                        OutlinedButton(
                            onClick = { authAction = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        ) { Text("Создать аккаунт") }
                    } else {
                        DiagnosticDetail("В этой сборке не указан адрес сервера аккаунтов.")
                    }
                }
            } else {
                SignedInProfile(app, active, onAddCar, onOpenCar, onOpenCars, onOpenSession, onOpenHistory)
            }
        }
    }
}

@Composable
private fun SignedInProfile(
    app: AutoDiagnosticApplication,
    account: AccountSession,
    onAddCar: () -> Unit,
    onOpenCar: (String) -> Unit,
    onOpenCars: () -> Unit,
    onOpenSession: (String) -> Unit,
    onOpenHistory: () -> Unit,
    history: SessionsViewModel = viewModel()
) {
    val data = remember(account.id) { app.accountData(account.id) }
    val state by history.uiState.collectAsStateWithLifecycle()
    val appearances by data.appearance.appearances.collectAsStateWithLifecycle()
    val syncStatus by app.accounts.syncStatus.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var profileNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(account.token) {
        try {
            app.accounts.refreshProfile(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The profile can use the name cached in the account session while offline.
        }
    }

    fun performAction(action: suspend () -> String?) {
        busy = true
        notice = null
        scope.launch {
            try {
                notice = action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = "Не удалось выполнить действие. Попробуй ещё раз."
            } finally {
                busy = false
            }
        }
    }

    ProfileIdentity(account, syncStatus, profileNotice) { editing = true }
    if (editing) EditProfileName(
        initial = account.displayName.orEmpty(),
        onDismiss = { editing = false },
        onSave = { updated ->
            val synced = app.accounts.renameProfile(account, updated)
            profileNotice = if (synced) null else "Имя сохранено на устройстве. Для синхронизации имени нужно обновить сервер."
            editing = false
        }
    )

    DiagnosticPanel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { DiagnosticTitle("Мои автомобили") }
            TextButton(
                onClick = onAddCar,
                modifier = Modifier.semantics { contentDescription = "Добавить автомобиль" }
            ) { Text("Добавить") }
        }
        if (state.isLoading) DiagnosticDetail("Загружаем автомобили…")
        else if (state.cars.isEmpty()) DiagnosticDetail("Добавь автомобиль, чтобы сохранять его диагностику.")
        state.cars.take(PREVIEW_COUNT).forEachIndexed { index, car ->
            if (index > 0) HorizontalDivider()
            ProfileRow(
                title = "${car.make} ${car.model}",
                detail = car.year?.let { "$it г." },
                onClick = { onOpenCar(car.id) }
            ) {
                VehicleIllustration(appearances[car.id] ?: VehicleAppearance(), Modifier.size(82.dp, 44.dp))
            }
        }
        if (state.cars.isNotEmpty()) TextButton(onClick = onOpenCars) { Text("Весь гараж") }
    }

    val cars = state.cars.associateBy { it.id }
    val problems = state.sessions.mapNotNull { session ->
        val result = state.latestResults[session.id]
        if (result?.status == "completed" && result.classId != null &&
            result.classId != "healthy" && !result.className.isNullOrBlank()
        ) session to result else null
    }.sortedByDescending { it.second.createdAtUtc }
    DiagnosticPanel {
        DiagnosticTitle("Обнаруженные проблемы")
        if (state.isLoading) DiagnosticDetail("Загружаем результаты…")
        else if (problems.isEmpty()) DiagnosticDetail("Пока нет сохранённых результатов с признаками неисправности.")
        problems.take(PREVIEW_COUNT).forEachIndexed { index, (session, result) ->
            if (index > 0) HorizontalDivider()
            val car = cars[session.carId]
            val detail = listOfNotNull(car?.let { "${it.make} ${it.model}" }, diagnosticTime(result.createdAtUtc))
                .joinToString(" · ")
            ProfileRow(checkNotNull(result.className), detail, { onOpenSession(session.id) }) {
                DiagnosticIllustration(diagnosticSymbol(result.classId), iconSize = 46.dp)
            }
        }
        TextButton(onClick = onOpenHistory) { Text("Вся история диагностики") }
    }

    DiagnosticPanel {
        DiagnosticTitle("Настройки аккаунта")
        TextButton(enabled = !busy, onClick = {
            performAction { app.adoptGuestHistory(account.id) }
        }) { Text("Перенести локальную историю") }
        TextButton(enabled = !busy, onClick = {
            performAction {
                if (data.repository.getAllSessions().any { it.status == AutoDiagnosticRepository.SESSION_STATUS_RECORDING }) {
                    "Сначала заверши запись."
                } else {
                    app.accounts.signOut()
                    null
                }
            }
        }) { Text("Выйти из аккаунта") }
        notice?.let { DiagnosticDetail(it) }
    }

}

@Composable
private fun ProfileIdentity(account: AccountSession, syncStatus: String, notice: String?, onEdit: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val login = "@${account.username}"
    Column(
        Modifier.fillMaxWidth()
            .background(Brush.linearGradient(listOf(colors.primary, colors.secondary)), PanelShape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(56.dp).background(colors.onPrimary.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                DashboardIcon(DashboardGlyph.Person, colors.onPrimary, 27.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    account.displayName ?: login, color = colors.onPrimary,
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                if (account.displayName != null) {
                    Text(login, color = colors.onPrimary.copy(alpha = 0.86f), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        TextButton(
            onClick = onEdit,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.onPrimary)
        ) { Text("Редактировать профиль") }
        val status = notice ?: syncStatus
        if (status.isNotBlank()) {
            Text(status, color = colors.onPrimary.copy(alpha = 0.89f), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ProfileRow(title: String, detail: String?, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DashboardIcon(DashboardGlyph.Arrow, MaterialTheme.colorScheme.primary, 20.dp)
    }
}

@Composable
private fun EditProfileName(initial: String, onDismiss: () -> Unit, onSave: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    DiagnosticPanel {
        DiagnosticTitle("Отображаемое имя")
        OutlinedTextField(
            name, { name = it }, Modifier.fillMaxWidth(),
            enabled = !saving, singleLine = true, label = { Text("Имя") }, shape = FieldShape,
            isError = error || name.length > 80,
            supportingText = when {
                name.length > 80 -> ({ Text("До 80 символов") })
                error -> ({ Text("Не удалось сохранить имя. Проверь подключение.") })
                else -> null
            }
        )
        DiagnosticButton(
            label = if (saving) "Сохраняем…" else "Сохранить",
            enabled = !saving && name.length <= 80,
            onClick = {
                saving = true
                error = false
                scope.launch {
                    try {
                        onSave(name)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = true
                    } finally {
                        saving = false
                    }
                }
            }
        )
        OutlinedButton(
            enabled = !saving, onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        ) { Text("Отмена") }
    }
}

private const val PREVIEW_COUNT = 3
