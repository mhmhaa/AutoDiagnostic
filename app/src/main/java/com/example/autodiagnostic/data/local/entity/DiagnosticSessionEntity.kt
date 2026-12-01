package com.example.autodiagnostic.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "diagnostic_sessions",
    foreignKeys = [
        ForeignKey(
            entity = CarEntity::class,
            parentColumns = ["id"],
            childColumns = ["car_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["car_id"]),
        Index(value = ["started_at_utc"])
    ]
)
data class DiagnosticSessionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "car_id")
    val carId: String,

    @ColumnInfo(name = "started_at_utc")
    val startedAtUtc: String,

    @ColumnInfo(name = "ended_at_utc")
    val endedAtUtc: String?,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Long?,

    @ColumnInfo(name = "status")
    val status: String,

    @ColumnInfo(name = "audio_file_path")
    val audioFilePath: String?,

    @ColumnInfo(name = "accelerometer_file_path")
    val accelerometerFilePath: String?,

    @ColumnInfo(name = "gyroscope_file_path")
    val gyroscopeFilePath: String?,

    @ColumnInfo(name = "metadata_file_path")
    val metadataFilePath: String?,

    @ColumnInfo(name = "schema_version")
    val schemaVersion: String,

    @ColumnInfo(name = "pipeline_version")
    val pipelineVersion: String?,

    @ColumnInfo(name = "notes")
    val notes: String?
)
