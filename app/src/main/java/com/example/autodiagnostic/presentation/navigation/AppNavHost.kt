package com.example.autodiagnostic.presentation.navigation

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.autodiagnostic.presentation.ui.cars.CarEditorScreen
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.presentation.ui.account.AccountScreen
import com.example.autodiagnostic.presentation.ui.account.PrivacyScreen
import com.example.autodiagnostic.presentation.ui.cars.CarsScreen
import com.example.autodiagnostic.presentation.ui.create_session.CreateSessionScreen
import com.example.autodiagnostic.presentation.ui.home.DashboardNavigation
import com.example.autodiagnostic.presentation.ui.home.DashboardSettings
import com.example.autodiagnostic.presentation.ui.home.DashboardTab
import com.example.autodiagnostic.presentation.ui.home.HomeScreen
import com.example.autodiagnostic.presentation.ui.session_detail.SessionDetailScreen
import com.example.autodiagnostic.presentation.ui.sessions.SessionsScreen

@Composable
fun AppNavHost(
    navController: NavHostController = rememberNavController(),
    restoreProfile: Boolean = false,
    onProfileVisible: (Boolean) -> Unit = {}
) {
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: AppRoutes.HOME
    val tab = when (currentRoute) {
        AppRoutes.HOME -> DashboardTab.HOME
        AppRoutes.CARS -> DashboardTab.GARAGE
        AppRoutes.SESSIONS -> DashboardTab.HISTORY
        else -> null
    }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var scrollHome by rememberSaveable { mutableIntStateOf(0) }
    val app = LocalContext.current.applicationContext as AutoDiagnosticApplication

    fun openProfile() {
        onProfileVisible(true)
        navController.navigate(AppRoutes.ACCOUNT) { launchSingleTop = true }
    }

    LaunchedEffect(navController) {
        if (restoreProfile && navController.currentDestination?.route != AppRoutes.ACCOUNT) openProfile()
    }
    LaunchedEffect(backStack) {
        backStack?.let { onProfileVisible(it.destination.route == AppRoutes.ACCOUNT) }
    }

    fun openTab(route: String) {
        if (route == currentRoute) {
            if (route == AppRoutes.HOME) scrollHome++
            return
        }
        navController.navigate(route) {
            popUpTo(AppRoutes.HOME) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val back: () -> Unit = { navController.popBackStack() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (tab != null) {
                DashboardNavigation(
                    tab,
                    onHome = { openTab(AppRoutes.HOME) },
                    onOpenSessions = { openTab(AppRoutes.SESSIONS) },
                    onOpenCars = { openTab(AppRoutes.CARS) },
                    onMore = { showSettings = true }
                )
            }
        }
    ) { padding ->
        NavHost(
            navController,
            startDestination = AppRoutes.HOME,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding)
        ) {
            composable(AppRoutes.HOME) {
                HomeScreen(
                    onOpenCars = { openTab(AppRoutes.CARS) },
                    onOpenSessions = { openTab(AppRoutes.SESSIONS) },
                    onOpenSession = { navController.navigate(AppRoutes.sessionDetail(it)) },
                    onCreateSession = { navController.navigate(AppRoutes.CREATE_SESSION) },
                    onViewCar = { navController.navigate(AppRoutes.editCar(it)) },
                    onOpenAccount = ::openProfile,
                    onAddCar = { navController.navigate(AppRoutes.NEW_CAR) },
                    onMore = { showSettings = true },
                    scrollRequest = scrollHome
                )
            }
            composable(AppRoutes.ACCOUNT) {
                AccountScreen(
                    app = app,
                    onBack = back,
                    onAddCar = { navController.navigate(AppRoutes.NEW_CAR) },
                    onOpenCar = { navController.navigate(AppRoutes.editCar(it)) },
                    onOpenCars = { openTab(AppRoutes.CARS) },
                    onOpenSession = { navController.navigate(AppRoutes.sessionDetail(it)) },
                    onOpenHistory = { openTab(AppRoutes.SESSIONS) }
                )
            }
            composable(AppRoutes.PRIVACY) { PrivacyScreen(onBack = back) }
            composable(AppRoutes.CARS) {
                CarsScreen(
                    onBack = back,
                    onAdd = { navController.navigate(AppRoutes.NEW_CAR) },
                    onOpenCar = { navController.navigate(AppRoutes.editCar(it)) }
                )
            }
            composable(AppRoutes.NEW_CAR) { CarEditorScreen(carId = null, onBack = back) }
            composable(AppRoutes.EDIT_CAR) { entry ->
                CarEditorScreen(carId = entry.arguments?.getString("carId"), onBack = back)
            }
            composable(AppRoutes.SESSIONS) {
                SessionsScreen(
                    onBack = back,
                    onCreateSession = { navController.navigate(AppRoutes.CREATE_SESSION) },
                    onOpenSession = { navController.navigate(AppRoutes.sessionDetail(it)) }
                )
            }
            composable(AppRoutes.CREATE_SESSION) {
                CreateSessionScreen(
                    onBack = back,
                    onCreated = { sessionId ->
                        navController.navigate(AppRoutes.sessionDetail(sessionId)) {
                            popUpTo(AppRoutes.CREATE_SESSION) { inclusive = true }
                        }
                    },
                    onOpenCars = { navController.navigate(AppRoutes.NEW_CAR) }
                )
            }
            composable(AppRoutes.SESSION_DETAIL) { entry ->
                val sessionId = entry.arguments?.getString("sessionId").orEmpty()
                SessionDetailScreen(
                    sessionId = sessionId,
                    onBack = back
                )
            }
            composable(AppRoutes.LEGACY_RESULT) { entry ->
                // Reopen a session if Android restores the old result route after an update.
                val sessionId = entry.arguments?.getString("sessionId").orEmpty()
                LaunchedEffect(sessionId) {
                    val sessionRoute = AppRoutes.sessionDetail(sessionId)
                    if (!navController.popBackStack(sessionRoute, inclusive = false)) {
                        navController.navigate(sessionRoute) { popUpTo(AppRoutes.LEGACY_RESULT) { inclusive = true } }
                    }
                }
            }
        }
    }
    if (showSettings) DashboardSettings(
        onDismiss = { showSettings = false },
        onOpenAccount = {
            showSettings = false
            openProfile()
        },
        onOpenPrivacy = {
            showSettings = false
            navController.navigate(AppRoutes.PRIVACY) { launchSingleTop = true }
        }
    )
}
