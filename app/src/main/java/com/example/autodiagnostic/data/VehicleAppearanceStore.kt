package com.example.autodiagnostic.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal enum class VehicleBody(val label: String) {
    SEDAN("Седан"), HATCHBACK("Хэтчбек"), WAGON("Универсал"), SUV("Кроссовер / внедорожник"),
    PICKUP("Пикап"), COUPE("Купе"), MINIVAN("Минивэн")
}

internal enum class VehiclePaint(val label: String, val rgb: Long) {
    BLUE("Синий", 0xFF2878D2), SILVER("Серебристый", 0xFF9BAAC2),
    GRAPHITE("Графитовый", 0xFF4F5970), WHITE("Белый", 0xFFE1EAF7),
    RED("Красный", 0xFFCD4A4E), GREEN("Зелёный", 0xFF4B937F)
}

internal data class VehicleAppearance(val body: VehicleBody? = null, val paint: VehiclePaint = VehiclePaint.BLUE)

internal class VehicleAppearanceStore(context: Context, accountId: String? = null) {
    private val preferences = context.getSharedPreferences(
        accountId?.let { "vehicle_appearance_$it" } ?: "vehicle_appearance", Context.MODE_PRIVATE
    )
    private val all = MutableStateFlow(
        preferences.all.keys.filter { it.startsWith(BODY) || it.startsWith(PAINT) }
            .map { it.substringAfter('/') }.distinct().associateWith(::read)
    )
    private val active = MutableStateFlow(preferences.getString(ACTIVE, null))
    val appearances = all.asStateFlow()
    val activeCarId = active.asStateFlow()

    fun save(id: String, appearance: VehicleAppearance) {
        preferences.edit().putString(BODY + id, appearance.body?.name)
            .putString(PAINT + id, appearance.paint.name).apply()
        all.update { it + (id to appearance) }
    }

    fun clear(id: String) {
        preferences.edit().remove(BODY + id).remove(PAINT + id).apply()
        all.update { it - id }
    }

    fun select(id: String) {
        if (active.value == id) return
        preferences.edit().putString(ACTIVE, id).apply()
        active.value = id
    }

    private fun read(id: String) = VehicleAppearance(
        VehicleBody.entries.firstOrNull { it.name == preferences.getString(BODY + id, null) },
        VehiclePaint.entries.firstOrNull { it.name == preferences.getString(PAINT + id, null) } ?: VehiclePaint.BLUE
    )

    private companion object {
        const val BODY = "body/"
        const val PAINT = "paint/"
        const val ACTIVE = "active_car"
    }
}
