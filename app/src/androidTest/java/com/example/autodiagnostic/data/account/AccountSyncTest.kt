package com.example.autodiagnostic.data.account

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.MainActivity
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.VehicleAppearanceStore
import com.example.autodiagnostic.data.VehicleBody
import com.example.autodiagnostic.data.VehiclePaint
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountSyncTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoDiagnosticApplication
    private val api = AccountApi()

    @Test
    fun historySyncAcrossAndroidRepositoriesKeepsDeviceFilesPrivate() = runBlocking {
        assumeTrue(api.configured)
        withContext(Dispatchers.IO) {
            val username = "sync_${UUID.randomUUID().toString().take(8)}"
            val password = UUID.randomUUID().toString()
            val first = api.signIn(
                username, password, register = true, consentVersion = RegistrationConsent.load(app.assets).version
            )
            val second = api.signIn(username, password, register = false)
            val guestDb = Room.inMemoryDatabaseBuilder(app, AutoDiagnosticDatabase::class.java).build()
            val firstDb = Room.inMemoryDatabaseBuilder(app, AutoDiagnosticDatabase::class.java).build()
            val secondDb = Room.inMemoryDatabaseBuilder(app, AutoDiagnosticDatabase::class.java).build()
            val guestRepo = AutoDiagnosticRepository(guestDb)
            val firstRepo = AutoDiagnosticRepository(firstDb)
            val secondRepo = AutoDiagnosticRepository(secondDb)
            val nameA = UUID.randomUUID().toString()
            val nameB = UUID.randomUUID().toString()
            val appearanceA = VehicleAppearanceStore(app, nameA)
            val appearanceB = VehicleAppearanceStore(app, nameB)
            val syncA = AccountSync(app, nameA, firstRepo, appearanceA)
            val syncB = AccountSync(app, nameB, secondRepo, appearanceB)
            val wave = File.createTempFile("account-test-", ".wav", app.cacheDir)
            try {
                val car = guestRepo.addCar("CarDiagnostics", "Sync")
                val appearance = VehicleAppearance(VehicleBody.SEDAN, VehiclePaint.RED)
                val session = guestRepo.createSession(
                    carId = car, status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED,
                    audioFilePath = wave.path, durationMs = 4120L
                )
                val result = guestRepo.saveDiagnosticResult(session, "completed", "audio_checks_passed",
                    "Test fixture", "healthy", "Штатная работа", 0.61)
                val oldHistory = checkNotNull(guestRepo.history(mapOf(car to appearance)))
                assertTrue(syncA.adoptGuest(oldHistory, guestRepo.getAllSessions()))
                assertEquals(wave.path, firstRepo.getSession(session)?.audioFilePath)
                assertEquals(wave.path, guestRepo.getSession(session)?.audioFilePath)
                assertTrue(syncA.update(api, first))
                assertTrue(syncB.update(api, second))
                assertEquals(appearance, appearanceB.appearances.value[car])
                assertEquals(4120L, secondRepo.getSession(session)?.durationMs)
                assertNull(secondRepo.getSession(session)?.audioFilePath)
                assertEquals("healthy", secondRepo.getResult(result)?.classId)
                assertEquals(wave.path, firstRepo.getSession(session)?.audioFilePath)
                assertTrue(wave.exists())
                val revision = api.history(first).revision
                assertTrue(syncA.update(api, first))
                assertTrue(syncB.update(api, second))
                assertEquals(revision, api.history(first).revision)

                val edit = checkNotNull(secondRepo.getCar(car))
                secondRepo.updateCar(edit.copy(model = "Updated"))
                assertTrue(syncB.update(api, second))
                assertTrue(syncA.update(api, first))
                assertEquals("Updated", firstRepo.getCar(car)?.model)
                assertEquals(wave.path, firstRepo.getSession(session)?.audioFilePath)

                // Independent offline additions must survive if both devices reconnect.
                val extraA = firstRepo.addCar("Local A", "Offline")
                val extraB = secondRepo.addCar("Local B", "Offline")
                assertTrue(syncA.update(api, first))
                assertTrue(syncB.update(api, second))
                assertTrue(syncA.update(api, first))
                assertEquals(setOf(car, extraA, extraB), firstRepo.getCars().map { it.id }.toSet())
                assertEquals(setOf(car, extraA, extraB), secondRepo.getCars().map { it.id }.toSet())
            } finally {
                wave.delete()
                for (id in listOf(nameA, nameB)) File(app.noBackupFilesDir, "account-history-$id").delete()
                guestDb.close()
                firstDb.close()
                secondDb.close()
                api.signOut(first)
                api.signOut(second)
            }
        }
    }

    @Test
    fun profileOpensFromHeaderAndShowsTheSignedInAccountHistory() {
        assumeTrue(api.configured)
        assumeTrue(app.accounts.session.value == null)
        val username = "ui_${UUID.randomUUID().toString().take(8)}"
        val password = UUID.randomUUID().toString()
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithContentDescription("Открыть профиль").performClick()
            await("Гостевой режим")
            await("Войти")
            await("Создать аккаунт").performClick()
            await("Имя в профиле").performTextInput("Глеб Тест")
            await("Логин").performTextInput(username)
            await("Пароль").performTextInput(password)
            await("Зарегистрироваться").performClick()
            compose.waitUntil(15_000) { app.accounts.session.value?.username == username }
            await("Мои автомобили")
            await("Обнаруженные проблемы")
            await("Глеб Тест")
            await("@$username")
            await("Редактировать профиль").performClick()
            await("Имя").performTextReplacement("Тестовый профиль")
            await("Сохранить").performClick()
            await("Тестовый профиль")
            val active = checkNotNull(app.accounts.session.value)
            assertEquals("Тестовый профиль", api.profile(active))
            val repo = app.accountData(active.id).repository
            runBlocking {
                val car = repo.addCar("Profile", "TestCar")
                val session = repo.createSession(car, status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED)
                repo.saveDiagnosticResult(session, "completed", "audio_checks_passed", "Test fixture",
                    "misfire", "Признаки пропусков воспламенения", 0.72)
            }
            await("Profile TestCar").performScrollTo().performClick()
            await("Автомобиль")
            compose.onNodeWithContentDescription("Назад").performClick()
            await("Признаки пропусков воспламенения").performScrollTo().performClick()
            await("Сеанс")
            compose.onNodeWithContentDescription("Назад").performClick()
            await("Добавить").performScrollTo().performClick()
            await("Новый автомобиль")
            compose.onNodeWithContentDescription("Назад").performClick()
            await("Выйти из аккаунта").performScrollTo().performClick()
            compose.waitUntil(15_000) { app.accounts.session.value == null }
            await("Гостевой режим")
            await("Войти").performClick()
            await("Логин").performTextInput(username)
            await("Пароль").performTextInput(password)
            await("Войти в аккаунт").performClick()
            compose.waitUntil(15_000) { app.accounts.session.value?.username == username }
            val saved = AccountSessionStore(app, api.baseUrl).load()
            assertEquals(username, saved?.username)
            assertNull(AccountSessionStore(app, "${api.baseUrl}/another").load())
            await("Тестовый профиль")
            await("Выйти из аккаунта").performScrollTo().performClick()
            compose.waitUntil(15_000) { app.accounts.session.value == null }
            assertNull(AccountSessionStore(app, api.baseUrl).load())
        }
    }

    private fun await(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        compose.waitUntil(12_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithText(text)
    }
}
