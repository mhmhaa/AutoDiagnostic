package com.example.autodiagnostic.presentation.navigation

object AppRoutes {
    const val HOME = "home"
    const val CARS = "cars"
    const val ACCOUNT = "account"
    const val PRIVACY = "privacy"
    const val NEW_CAR = "vehicle/new"
    const val EDIT_CAR = "vehicle/edit/{carId}"
    const val SESSIONS = "sessions"
    const val CREATE_SESSION = "create_session"
    const val SESSION_DETAIL = "session_detail/{sessionId}"
    const val LEGACY_RESULT = "result/{sessionId}"

    fun sessionDetail(sessionId: String): String = "session_detail/$sessionId"

    fun editCar(carId: String): String = "vehicle/edit/$carId"
}
