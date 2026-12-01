package com.example.autodiagnostic.domain.model

sealed interface OperationResult<out T> {
    data class Success<T>(val value: T) : OperationResult<T>

    data class Failure(val reasonCode: String, val message: String) : OperationResult<Nothing>
}
