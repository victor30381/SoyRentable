package com.personal.rentabilidad

import kotlin.math.abs

fun main() {
    val example = ProfitCalculator.evaluate(4282f, 6.8f, 25f, 600f, 12000f, 3f, 2.5f)
    check(abs(example.pesosPorKm - 629.7059f) <= .001f)
    check(abs(example.pesosPorHora - 10276.8f) <= .002f)
    check(example.status == ProfitabilityStatus.ROJO)
    fun status(fare: Float, km: Float, min: Float, perKm: Float = 600f,
               perHour: Float = 12000f, maxPickup: Float = 3f, pickup: Float? = 2.5f) =
        ProfitCalculator.evaluate(fare, km, min, perKm, perHour, maxPickup, pickup).status
    check(status(4282f, 6.8f, 25f, perHour = 10000f) == ProfitabilityStatus.VERDE)
    check(status(5000f, 8.5f, 25f) == ProfitabilityStatus.ROJO) // crosses only the hourly minimum
    check(status(5000f, 8f, 25f) == ProfitabilityStatus.VERDE) // hourly exactly at the minimum
    check(status(6000f, 10f, 30f, pickup = 3f) == ProfitabilityStatus.VERDE) // exact thresholds and pickup limit
    check(status(6000f, 10f, 30f, pickup = 3.1f) == ProfitabilityStatus.ROJO)
    check(status(6000f, 10f, 30f, maxPickup = 0f, pickup = 9f) == ProfitabilityStatus.VERDE)
    check(status(6000f, 10f, 0f) == ProfitabilityStatus.ROJO)
    check(status(6000f, 0f, 12f) == ProfitabilityStatus.ROJO)
    println("Bruto verificado: tarifa 4282, 629.71/km, 10276.80/h; exige ambos mínimos. Casos de límite correctos.")
}
