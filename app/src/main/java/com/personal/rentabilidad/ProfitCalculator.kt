package com.personal.rentabilidad

/**
 * Estado del semáforo de rentabilidad.
 */
enum class ProfitabilityStatus {
    VERDE,
    AMARILLO,
    ROJO
}

/**
 * Resultado completo del cálculo de rentabilidad de un viaje.
 */
data class ProfitResult(
    val tarifa: Float,
    val kmTotales: Float,
    val minutosTotales: Float,
    val costoViaje: Float,
    val gananciaNeta: Float,
    val pesosPorKmNeto: Float,
    val pesosPorHoraNeto: Float,
    val status: ProfitabilityStatus,
    val kmRecogida: Float? = null,
    val excedeMaxRecogida: Boolean = false
)

/**
 * Calculadora de rentabilidad neta por kilómetro y por hora.
 */
object ProfitCalculator {

    private const val NEAR_THRESHOLD_RATIO = 0.85f

    fun calculate(
        tarifa: Float,
        kmTotales: Float,
        minutosTotales: Float,
        config: ConfigManager,
        kmRecogida: Float? = null
    ): ProfitResult {
        val safeKm = if (kmTotales > 0f) kmTotales else 0.1f
        val safeMin = if (minutosTotales > 0f) minutosTotales else 1f

        val costoViaje = safeKm * config.costoKm
        val gananciaNeta = tarifa - costoViaje
        val pesosPorKmNeto = gananciaNeta / safeKm
        val pesosPorHoraNeto = (gananciaNeta / safeMin) * 60f

        val meetsKm = pesosPorKmNeto >= config.minPesosKm
        val meetsHora = pesosPorHoraNeto >= config.minPesosHora

        val nearKm = pesosPorKmNeto >= config.minPesosKm * NEAR_THRESHOLD_RATIO
        val nearHora = pesosPorHoraNeto >= config.minPesosHora * NEAR_THRESHOLD_RATIO

        val excedeMaxRecogida = config.maxKmRecogida > 0f &&
            kmRecogida != null &&
            kmRecogida > config.maxKmRecogida

        val status = when {
            excedeMaxRecogida -> ProfitabilityStatus.ROJO
            meetsKm && meetsHora -> ProfitabilityStatus.VERDE
            meetsKm || meetsHora || (nearKm && nearHora) -> ProfitabilityStatus.AMARILLO
            else -> ProfitabilityStatus.ROJO
        }

        return ProfitResult(
            tarifa = tarifa,
            kmTotales = safeKm,
            minutosTotales = safeMin,
            costoViaje = costoViaje,
            gananciaNeta = gananciaNeta,
            pesosPorKmNeto = pesosPorKmNeto,
            pesosPorHoraNeto = pesosPorHoraNeto,
            status = status,
            kmRecogida = kmRecogida,
            excedeMaxRecogida = excedeMaxRecogida
        )
    }
}
