package com.personal.rentabilidad

/**
 * Estado del semáforo de rentabilidad (solo Verde o Rojo).
 */
enum class ProfitabilityStatus {
    VERDE,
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
    val excedeMaxRecogida: Boolean = false,
    val tieneTiempo: Boolean = false
)

/**
 * Calculadora de rentabilidad neta por kilómetro y por hora.
 */
object ProfitCalculator {

    fun calculate(
        tarifa: Float,
        kmTotales: Float,
        minutosTotales: Float,
        config: ConfigManager,
        kmRecogida: Float? = null
    ): ProfitResult {
        val safeKm = if (kmTotales > 0f) kmTotales else 0.1f
        val tieneTiempo = minutosTotales > 0f
        val safeMin = if (tieneTiempo) minutosTotales else 1f

        val costoViaje = safeKm * config.costoKm
        val gananciaNeta = tarifa - costoViaje
        val pesosPorKmNeto = gananciaNeta / safeKm
        val pesosPorHoraNeto = if (tieneTiempo) {
            (gananciaNeta / safeMin) * 60f
        } else {
            0f
        }

        val meetsKm = pesosPorKmNeto >= config.minPesosKm
        // Si la oferta no informa duración, el mínimo por hora no se puede
        // evaluar: se decide solo por $/km y por el máximo de recogida.
        val meetsHora = !tieneTiempo || pesosPorHoraNeto >= config.minPesosHora

        val excedeMaxRecogida = config.maxKmRecogida > 0f &&
            kmRecogida != null &&
            kmRecogida > config.maxKmRecogida

        val status = if (!excedeMaxRecogida && meetsKm && meetsHora) {
            ProfitabilityStatus.VERDE
        } else {
            ProfitabilityStatus.ROJO
        }

        return ProfitResult(
            tarifa = tarifa,
            kmTotales = safeKm,
            minutosTotales = if (tieneTiempo) safeMin else 0f,
            costoViaje = costoViaje,
            gananciaNeta = gananciaNeta,
            pesosPorKmNeto = pesosPorKmNeto,
            pesosPorHoraNeto = pesosPorHoraNeto,
            status = status,
            kmRecogida = kmRecogida,
            excedeMaxRecogida = excedeMaxRecogida,
            tieneTiempo = tieneTiempo
        )
    }
}
