package com.example.autodiagnostic.domain.model

internal const val EXPERIMENTAL_RHYTHM_PIPELINE = "engine-rhythm-v1"
internal const val POLZA_PIPELINE = "polza-acoustic-summary-v1"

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
