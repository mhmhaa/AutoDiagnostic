package com.example.autodiagnostic.data.account

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.MainActivity
import com.example.autodiagnostic.presentation.ui.account.AccountAuthScreen
import com.example.autodiagnostic.presentation.ui.theme.AutoDiagnosticTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountPrivacyTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun policyIsAvailableAndRegistrationRequiresExplicitConsent() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithText("Ещё").performClick()
            compose.onNodeWithText("Политика конфиденциальности").performClick()
            compose.onNodeWithText("Записи и файлы").assertIsDisplayed()

            scenario.onActivity { activity ->
                val app = activity.application as AutoDiagnosticApplication
                activity.setContent {
                    AutoDiagnosticTheme {
                        AccountAuthScreen(app, registering = true, onBack = {})
                    }
                }
            }
            compose.onNodeWithText("Логин").performTextInput("test_registration")
            compose.onNodeWithText("Пароль").performTextInput("test-password-123")
            compose.onNodeWithText("Зарегистрироваться").performScrollTo().assertIsNotEnabled()

            compose.onNodeWithText("Политика конфиденциальности").performScrollTo().performClick()
            compose.onNodeWithText("Записи и файлы").assertIsDisplayed()
            compose.onNodeWithContentDescription("Назад").performClick()
            compose.onNodeWithText("Текст согласия на обработку данных").performScrollTo().performClick()
            compose.onNodeWithText("Для чего нужны данные").assertIsDisplayed()
            compose.onNodeWithContentDescription("Назад").performClick()
            compose.onNodeWithText("Зарегистрироваться").performScrollTo().assertIsNotEnabled()

            val consent = compose.onNodeWithText("Я согласен на обработку персональных данных")
            consent.performScrollTo().performClick()
            compose.onNodeWithText("Зарегистрироваться").performScrollTo().assertIsEnabled()
            consent.performScrollTo().performClick()
            compose.onNodeWithText("Зарегистрироваться").performScrollTo().assertIsNotEnabled()
        }
    }
}
