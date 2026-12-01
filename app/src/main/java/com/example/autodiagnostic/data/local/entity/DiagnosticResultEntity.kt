package com.example.autodiagnostic.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "diagnostic_results",
    foreignKeys = [
        ForeignKey(
            entity = DiagnosticSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [Index(value = ["session_id"])]
)
data class DiagnosticResultEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "status")
    val status: String,

    @ColumnInfo(name = "class_id")
    val classId: String?,

    @ColumnInfo(name = "class_name")
    val className: String?,

    @ColumnInfo(name = "confidence")
    val confidence: Double?,

    @ColumnInfo(name = "quality_status")
    val qualityStatus: String,

    @ColumnInfo(name = "reason_code")
    val reasonCode: String?,

    @ColumnInfo(name = "model_id")
    val modelId: String?,

    @ColumnInfo(name = "model_version")
    val modelVersion: String?,

    @ColumnInfo(name = "pipeline_version")
    val pipelineVersion: String?,

    @ColumnInfo(name = "created_at_utc")
    val createdAtUtc: String,

    @ColumnInfo(name = "warning")
    val warning: String
)
