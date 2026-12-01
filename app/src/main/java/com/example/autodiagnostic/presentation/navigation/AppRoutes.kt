package com.example.autodiagnostic.presentation.navigation

object AppRoutes {
    const val HOME = "home"
    const val CARS = "cars"
    const val SESSIONS = "sessions"
    const val CREATE_SESSION = "create_session"
    const val SESSION_DETAIL = "session_detail/{sessionId}"
    const val RESULT = "result/{sessionId}"

    fun sessionDetail(sessionId: String): String = "session_detail/$sessionId"

    fun result(sessionId: String): String = "result/$sessionId"
}
