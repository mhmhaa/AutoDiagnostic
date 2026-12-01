package com.example.autodiagnostic.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.autodiagnostic.presentation.ui.create_session.CreateSessionScreen
import com.example.autodiagnostic.presentation.ui.cars.CarsScreen
import com.example.autodiagnostic.presentation.ui.home.HomeScreen
import com.example.autodiagnostic.presentation.ui.result.ResultScreen
import com.example.autodiagnostic.presentation.ui.session_detail.SessionDetailScreen
import com.example.autodiagnostic.presentation.ui.sessions.SessionsScreen

@Composable
fun AppNavHost(navController: NavHostController = rememberNavController()) {
    NavHost(navController = navController, startDestination = AppRoutes.HOME) {
        composable(AppRoutes.HOME) {
            HomeScreen(
                onOpenCars = { navController.navigate(AppRoutes.CARS) },
                onOpenSessions = { navController.navigate(AppRoutes.SESSIONS) },
                onCreateSession = { navController.navigate(AppRoutes.CREATE_SESSION) }
            )
        }
        composable(AppRoutes.CARS) {
            CarsScreen(onBack = { navController.popBackStack() })
        }
        composable(AppRoutes.SESSIONS) {
            SessionsScreen(
                onBack = { navController.popBackStack() },
                onCreateSession = { navController.navigate(AppRoutes.CREATE_SESSION) },
                onOpenSession = { sessionId -> navController.navigate(AppRoutes.sessionDetail(sessionId)) }
            )
        }
        composable(AppRoutes.CREATE_SESSION) {
            CreateSessionScreen(
                onBack = { navController.popBackStack() },
                onCreated = { sessionId ->
                    navController.navigate(AppRoutes.sessionDetail(sessionId)) {
                        popUpTo(AppRoutes.CREATE_SESSION) { inclusive = true }
                    }
                },
                onOpenCars = { navController.navigate(AppRoutes.CARS) }
            )
        }
        composable(AppRoutes.SESSION_DETAIL) { entry ->
            val sessionId = entry.arguments?.getString("sessionId").orEmpty()
            SessionDetailScreen(
                sessionId = sessionId,
                onBack = { navController.popBackStack() },
                onOpenResult = { id -> navController.navigate(AppRoutes.result(id)) }
            )
        }
        composable(AppRoutes.RESULT) { entry ->
            val sessionId = entry.arguments?.getString("sessionId").orEmpty()
            ResultScreen(
                sessionId = sessionId,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
