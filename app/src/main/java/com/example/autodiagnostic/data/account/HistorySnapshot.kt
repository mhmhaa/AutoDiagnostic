package com.example.autodiagnostic.data.account

import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.VehicleBody
import com.example.autodiagnostic.data.VehiclePaint
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

internal data class RemoteHistory(val revision: Long, val history: HistorySnapshot) {
    companion object {
        fun read(json: JSONObject) = RemoteHistory(json.getLong("revision"), HistorySnapshot.read(json.getJSONObject("history")))
    }
}

internal data class HistoryRow(val canonical: String) {
    val json: JSONObject get() = JSONObject(canonical)

    companion object {
        fun read(json: JSONObject): HistoryRow {
            val ordered = JSONObject()
            for (key in json.keys().asSequence().sorted()) {
                val value = json.get(key)
                ordered.put(key, if (key.endsWith("_utc") && value is String) utc(value) else value)
            }
            return HistoryRow(ordered.toString())
        }

        fun fields(vararg fields: Pair<String, Any?>): HistoryRow = read(JSONObject().apply {
            fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
        })

        private fun utc(value: String): String = Instant.parse(value).truncatedTo(ChronoUnit.MICROS).toString()
    }
}

internal data class HistorySnapshot(
    val cars: Map<String, HistoryRow> = emptyMap(),
    val sessions: Map<String, HistoryRow> = emptyMap(),
    val results: Map<String, HistoryRow> = emptyMap()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("cars", JSONArray(cars.toSortedMap().values.map { it.json }))
        .put("sessions", JSONArray(sessions.toSortedMap().values.map { it.json }))
        .put("results", JSONArray(results.toSortedMap().values.map { it.json }))

    companion object {
        fun read(json: JSONObject): HistorySnapshot {
            fun rows(key: String): Map<String, HistoryRow> {
                val items = json.getJSONArray(key)
                return (0 until items.length()).associate { index ->
                    val row = items.getJSONObject(index)
                    row.getString("id") to HistoryRow.read(row)
                }
            }
            return HistorySnapshot(rows("cars"), rows("sessions"), rows("results"))
        }

        fun merge(base: HistorySnapshot, local: HistorySnapshot, remote: HistorySnapshot): HistorySnapshot {
            val cars = mergeRows(base.cars, local.cars, remote.cars)
            val sessions = mergeRows(base.sessions, local.sessions, remote.sessions)
                .filterValues { it.json.getString("car_id") in cars }
            val results = mergeRows(base.results, local.results, remote.results)
                .filterValues { it.json.getString("session_id") in sessions }
            return HistorySnapshot(cars, sessions, results)
        }

        private fun mergeRows(
            base: Map<String, HistoryRow>, local: Map<String, HistoryRow>, remote: Map<String, HistoryRow>
        ): Map<String, HistoryRow> = buildMap {
            for (id in base.keys + local.keys + remote.keys) {
                val previous = base[id]
                val onDevice = local[id]
                val chosen = if (onDevice != previous) onDevice else remote[id]
                if (chosen != null) put(id, chosen)
            }
        }
    }
}

internal fun CarEntity.historyRow(appearance: VehicleAppearance?) = HistoryRow.fields(
    "id" to id, "make" to make, "model" to model, "year" to year, "engine_type" to engineType,
    "engine_displacement_liters" to engineDisplacementLiters, "notes" to notes,
    "body" to appearance?.body?.name, "paint" to appearance?.paint?.name,
    "created_at_utc" to createdAtUtc, "updated_at_utc" to updatedAtUtc
)

internal fun DiagnosticSessionEntity.historyRow() = HistoryRow.fields(
    "id" to id, "car_id" to carId, "started_at_utc" to startedAtUtc, "ended_at_utc" to endedAtUtc,
    "duration_ms" to durationMs, "status" to status, "schema_version" to schemaVersion,
    "pipeline_version" to pipelineVersion, "notes" to notes
)

internal fun DiagnosticResultEntity.historyRow() = HistoryRow.fields(
    "id" to id, "session_id" to sessionId, "status" to status, "class_id" to classId,
    "class_name" to className, "confidence" to confidence, "quality_status" to qualityStatus,
    "reason_code" to reasonCode, "model_id" to modelId, "model_version" to modelVersion,
    "pipeline_version" to pipelineVersion, "created_at_utc" to createdAtUtc, "warning" to warning
)

internal fun HistoryRow.car(): CarEntity = json.run {
    CarEntity(getString("id"), getString("make"), getString("model"),
        optional("year") { getInt("year") }, text("engine_type"),
        optional("engine_displacement_liters") { getDouble("engine_displacement_liters") },
        text("notes"), getString("created_at_utc"), getString("updated_at_utc"))
}

internal fun HistoryRow.appearance(): VehicleAppearance? = json.run {
    val body = VehicleBody.entries.firstOrNull { it.name == text("body") }
    val paint = VehiclePaint.entries.firstOrNull { it.name == text("paint") }
    if (body == null && paint == null) null else VehicleAppearance(body, paint ?: VehiclePaint.BLUE)
}

internal fun HistoryRow.session(existing: DiagnosticSessionEntity?): DiagnosticSessionEntity = json.run {
    DiagnosticSessionEntity(getString("id"), getString("car_id"), getString("started_at_utc"), text("ended_at_utc"),
        optional("duration_ms") { getLong("duration_ms") }, getString("status"),
        existing?.audioFilePath, existing?.accelerometerFilePath, existing?.gyroscopeFilePath, existing?.metadataFilePath,
        getString("schema_version"), text("pipeline_version"), text("notes"))
}

internal fun HistoryRow.result(): DiagnosticResultEntity = json.run {
    DiagnosticResultEntity(getString("id"), getString("session_id"), getString("status"), text("class_id"),
        text("class_name"), optional("confidence") { getDouble("confidence") }, getString("quality_status"),
        text("reason_code"), text("model_id"), text("model_version"), text("pipeline_version"),
        getString("created_at_utc"), getString("warning"))
}

private fun JSONObject.text(key: String): String? = optional(key) { getString(key) }

private inline fun <T> JSONObject.optional(key: String, get: () -> T): T? = if (isNull(key)) null else get()
