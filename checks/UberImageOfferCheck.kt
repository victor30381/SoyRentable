package com.personal.rentabilidad

import kotlin.math.abs

fun main(args: Array<String>) {
    val real = listOf("+820 ARS", "2 Uberx", "_ 3.400 ARS", "944 ARS/km est.", "5 min (1.2 km)", "13 min (2.4 km)")
    val offer = checkNotNull(UberImageOffer.parse(real))
    check(offer.fare == 3400f && offer.pickupMin == 5f && offer.totalMin == 18f && abs(offer.totalKm - 3.6f) < 0.001f)
    check(UberImageOffer.parse(real + "Aceptar") == offer)
    check(UberImageOffer.parse(real + real) == null)
    check(UberImageOffer.parse(real.dropLast(1)) == null)
    check(UberImageOffer.parse(real.filterNot { it.endsWith("3.400 ARS") }) == null)
    check(UberImageOffer.parse(real.filterNot { it.contains("/km") }) == null)
    check(UberImageOffer.parse(real.toMutableList().apply { add(3, "2.100 ARS") }) == null)
    check(UberImageOffer.parse(real.drop(2)) == null)
    check(UberImageOffer.parse(listOf("Uber Comfort", "4.450,50 ARS", "2 min (500 m)", "8 min (4,8 km)", "Aceptar"))?.pickupKm == .5f)
    val split = listOf("UberX Exclusiva", "3.400", "ARS", "944 ARS", "/km", "5 min.", "(1,2 km)",
        "Calle de prueba sin datos", "13 min de viaje", "(", "2.4 km)", "Aceptar")
    check(UberImageOffer.parse(split) == offer)
    check(UberImageOffer.parse(listOf("UberX", "3.400 ARS", "5 min · 1.2 km", "2.4 km · 13 min", "Aceptar")) == offer)
    check(UberImageOffer.parse(listOf("UberX", "3.400 ARS", "1 - 5 min (1.2 km)", "13 min (2.4 km)", "Aceptar")) == null)
    check(UberImageOffer.parse(listOf("UberX", "3.400 ARS", "5 min", "Calle de prueba", "1.2 km", "13 min (2.4 km)", "Aceptar")) == null)
    check(UberImageOffer.parse(listOf("UberX", "3.400 ARS", "5 min (1.2 km)", "13 min (2.4 km)", "7 min (3 km)", "Aceptar")) == null)
    check(UberImageOffer.parse(listOf("UberX", "3.400 ARS", "5 min (1.2 km)", "13 min", "Aceptar")) == null)
    println("15 offer-reader cases passed")
    if (args.isNotEmpty()) {
        val capturedText = java.io.File(args.single()).readLines()
        check(UberImageOffer.parse(capturedText) == offer)
        println("Captured image text produced the correct fare and route.")
    }
}
