package com.example.autodiagnostic.domain.model

data class ModelInput(
    val sessionId: String,
    val pipelineVersion: String,
    val payload: ByteArray
)

data class ModelOutput(
    val classId: String?,
    val className: String?,
    val confidence: Double?,
    val qualityStatus: String,
    val reasonCode: String?,
    val warning: String
)
