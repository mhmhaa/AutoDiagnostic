package com.example.autodiagnostic.domain.ports

import com.example.autodiagnostic.domain.model.OperationResult

interface SignalCapture {
    suspend fun start(sessionId: String): OperationResult<Unit>

    suspend fun stop(sessionId: String): OperationResult<Unit>
}
