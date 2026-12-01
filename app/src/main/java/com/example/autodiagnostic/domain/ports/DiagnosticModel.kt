package com.example.autodiagnostic.domain.ports

import com.example.autodiagnostic.domain.model.ModelInput
import com.example.autodiagnostic.domain.model.ModelOutput
import com.example.autodiagnostic.domain.model.OperationResult

interface DiagnosticModel {
    suspend fun predict(input: ModelInput): OperationResult<ModelOutput>
}
