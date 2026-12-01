package com.example.autodiagnostic.presentation.state

sealed interface OperationState {
    data object Idle : OperationState
    data object InProgress : OperationState
    data class Success(val message: String) : OperationState
    data class Error(val message: String) : OperationState
}
