package com.example.autodiagnostic

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.VehicleAppearanceStore
import com.example.autodiagnostic.data.VehicleBody
import com.example.autodiagnostic.data.VehiclePaint
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GarageFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun editingPersistsAndTheCarouselAndHistoryUseCarIds() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as AutoDiagnosticApplication
        val repository = app.repository
        app.awaitRecordingRecovery()
        val preferences = context.getSharedPreferences("vehicle_appearance", Context.MODE_PRIVATE)
        val previous = preferences.getString("active_car", null)
        val suffix = UUID.randomUUID().toString().take(4)
        val modelA = "A-$suffix"
        val modelB = "B-$suffix"
        val firstName = "000-QA $modelA"
        val secondName = "000-QA $modelB"
        val first = repository.addCar("000-QA", modelA, 2016)
        val second = repository.addCar("000-QA", modelB, 2018)
        val firstSession = repository.createSession(first)
        val secondSession = repository.createSession(second)

        try {
            app.vehicleAppearance.select(first)
            ActivityScenario.launch(MainActivity::class.java).use {
                awaitText("Автомобиль").performClick()
                awaitText("История").assertIsDisplayed()
                awaitText(firstName).performClick()
                awaitText("Пикап").performScrollTo().performClick()
                compose.onNodeWithContentDescription("Красный").performScrollTo().performClick()
                awaitText("Сохранить").performScrollTo().performClick()
                awaitText("Мой гараж").assertIsDisplayed()
                assertEquals(VehicleAppearance(VehicleBody.PICKUP, VehiclePaint.RED),
                    VehicleAppearanceStore(context).appearances.value[first])
                assertEquals(first, repository.getSession(firstSession)?.carId)

                awaitText("Главная").performClick()
                awaitText(firstName).assertIsDisplayed()
                compose.onNodeWithContentDescription("Открыть $firstName").performTouchInput { swipeLeft() }
                awaitText(secondName).assertIsDisplayed()
                awaitText("Начать диагностику").performClick()
                awaitText(secondName).assertIsSelected()
                compose.onNodeWithContentDescription("Назад").performClick()

                awaitText("История").performClick()
                awaitText("Фильтр по автомобилю").assertIsDisplayed()
                awaitText("$firstName · 2016 г.").performClick().assertIsSelected()
                awaitText(firstName).assertIsDisplayed()
                compose.onNodeWithText(secondName).assertDoesNotExist()
                awaitText("Автомобиль").assertIsDisplayed()
            }
        } finally {
            repository.deleteSessionWithResults(firstSession)
            repository.deleteSessionWithResults(secondSession)
            repository.deleteCarIfNoSessions(first)
            repository.deleteCarIfNoSessions(second)
            preferences.edit().remove("body/$first").remove("paint/$first").putString("active_car", previous).commit()
        }
    }

    private fun awaitText(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithText(text)
    }
}
