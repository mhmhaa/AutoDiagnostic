package com.example.autodiagnostic.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "cars")
data class CarEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "make")
    val make: String,

    @ColumnInfo(name = "model")
    val model: String,

    @ColumnInfo(name = "year")
    val year: Int?,

    @ColumnInfo(name = "engine_type")
    val engineType: String?,

    @ColumnInfo(name = "engine_displacement_liters")
    val engineDisplacementLiters: Double?,

    @ColumnInfo(name = "notes")
    val notes: String?,

    @ColumnInfo(name = "created_at_utc")
    val createdAtUtc: String,

    @ColumnInfo(name = "updated_at_utc")
    val updatedAtUtc: String
)
