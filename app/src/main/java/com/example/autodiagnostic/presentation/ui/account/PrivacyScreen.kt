package com.example.autodiagnostic.presentation.ui.account

import androidx.compose.runtime.Composable
import com.example.autodiagnostic.data.account.RegistrationConsent
import com.example.autodiagnostic.presentation.ui.components.DiagnosticDetail
import com.example.autodiagnostic.presentation.ui.components.DiagnosticPanel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScreen
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScroll
import com.example.autodiagnostic.presentation.ui.components.DiagnosticTitle

@Composable
internal fun PrivacyScreen(onBack: () -> Unit) {
    DiagnosticScreen("Политика конфиденциальности", onBack) {
        DiagnosticScroll {
            PrivacySection(
                "Аккаунт и синхронизация",
                "При регистрации сервер получает логин, пароль и имя, если оно указано. " +
                    "Пароль хранится в виде хеша. При входе синхронизируются сведения об автомобилях, " +
                    "метаданные сеансов и результаты диагностики. При создании аккаунта сервер сохраняет факт, время и версию согласия. " +
                    "Локальной диагностикой можно пользоваться в гостевом режиме."
            )
            PrivacySection(
                "Записи и файлы",
                "Микрофон используется после разрешения Android и нажатия кнопки записи. " +
                    "Аудио, данные датчиков и копии выбранных WAV хранятся на устройстве. " +
                    "Локальная нейросеть анализирует звук на устройстве."
            )
            PrivacySection(
                "Обращения по данным",
                "Вопросы об обработке данных, запросы на исправление или удаление данных можно направить на $PRIVACY_EMAIL. " +
                    "Сведения об операторе в этой учебной сборке ещё не указаны."
            )
        }
    }
}

@Composable
internal fun AccountConsentScreen(consent: RegistrationConsent, onBack: () -> Unit) {
    DiagnosticScreen("Согласие на обработку данных", onBack) {
        DiagnosticScroll {
            DiagnosticDetail("Версия ${consent.version}")
            consent.sections.forEach { (title, body) -> PrivacySection(title, body) }
        }
    }
}

private const val PRIVACY_EMAIL = "my_cardiagnostics_supp0rt@mail.ru"

@Composable
private fun PrivacySection(title: String, detail: String) {
    DiagnosticPanel {
        DiagnosticTitle(title)
        DiagnosticDetail(detail)
    }
}
