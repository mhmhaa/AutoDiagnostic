package com.example.autodiagnostic.domain.ports

import com.example.autodiagnostic.domain.model.ModelInput
import com.example.autodiagnostic.domain.model.OperationResult

interface SignalProcessingPipeline {
    suspend fun process(sessionId: String): OperationResult<ModelInput>
}
