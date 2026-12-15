package com.personal.rentabilidad

enum class ProfitabilityStatus { VERDE, ROJO }

data class ProfitResult(
    val tarifa: Float,
    val kmTotales: Float,
    val minutosTotales: Float,
    val pesosPorKm: Float,
    val pesosPorHora: Float,
    val status: ProfitabilityStatus,
    val kmRecogida: Float? = null,
    val excedeMaxRecogida: Boolean = false,
    val tieneTiempo: Boolean = false
)

/** Evalúa la tarifa ofrecida, sin aplicar deducciones. */
object ProfitCalculator {
    fun calculate(
        tarifa: Float,
        kmTotales: Float,
        minutosTotales: Float,
        config: ConfigManager,
        kmRecogida: Float? = null
    ): ProfitResult = evaluate(tarifa, kmTotales, minutosTotales, config.minPesosKm,
        config.minPesosHora, config.maxKmRecogida, kmRecogida)

    internal fun evaluate(
        tarifa: Float,
        kmTotales: Float,
        minutosTotales: Float,
        minPesosKm: Float,
        minPesosHora: Float,
        maxKmRecogida: Float,
        kmRecogida: Float? = null
    ): ProfitResult {
        val fareValid = tarifa.isFinite() && tarifa > 0f
        val hasDistance = kmTotales.isFinite() && kmTotales > 0f
        val hasTime = minutosTotales.isFinite() && minutosTotales > 0f
        val pickup = kmRecogida?.takeIf { it.isFinite() && it >= 0f }
        val exceedsPickup = maxKmRecogida > 0f && pickup != null && pickup > maxKmRecogida
        val byKm = if (fareValid && hasDistance) tarifa / kmTotales else 0f
        val byHour = if (fareValid && hasTime) (tarifa / minutosTotales) * 60f else 0f

        // No se recomienda aceptar si no se pueden comprobar ambos mínimos.
        val valid = fareValid && hasDistance && hasTime && !exceedsPickup &&
            minPesosKm.isFinite() && minPesosHora.isFinite() && maxKmRecogida.isFinite() &&
            minPesosKm > 0f && minPesosHora > 0f && maxKmRecogida >= 0f &&
            byKm.isFinite() && byHour.isFinite() && byKm >= minPesosKm && byHour >= minPesosHora
        return ProfitResult(
            tarifa = if (fareValid) tarifa else 0f,
            kmTotales = if (hasDistance) kmTotales else 0f,
            minutosTotales = if (hasTime) minutosTotales else 0f,
            pesosPorKm = byKm.takeIf(Float::isFinite) ?: 0f,
            pesosPorHora = byHour.takeIf(Float::isFinite) ?: 0f,
            status = if (valid) ProfitabilityStatus.VERDE else ProfitabilityStatus.ROJO,
            kmRecogida = pickup,
            excedeMaxRecogida = exceedsPickup,
            tieneTiempo = hasTime
        )
    }
}
