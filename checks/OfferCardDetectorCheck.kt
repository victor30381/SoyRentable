package com.personal.rentabilidad

// Datos ficticios; no se necesita Uber ni una cuenta para verificar el analizador.
fun main() {
    val articulated = listOf("Aceptar", "$ 8.500", "4 min (1,2 km)", "16 min (8,8 km)")
    check(OfferCardDetector.detect(articulated, articulated, true)?.tarifa == 8500f)
    val card = "UberX · $ 8.500 · 4 min (1,2 km) · 16 min (8,8 km)"
    val result = checkNotNull(OfferCardDetector.detect(listOf(card), emptyList(), true))
    check(result.tarifa == 8500f && result.kmTotales == 10f && result.minutosTotales == 20f)
    check(result.kmRecogida == 1.2f)
    check(OfferCardDetector.detect(listOf(card), listOf("Aceptar", "1,2 km"), true) == result)
    check(OfferCardDetector.detect(listOf(card, card), emptyList(), true) == result)
    check(OfferCardDetector.detect(listOf(card, card.replace("8.500", "9.500")), emptyList(), true) == null)
    check(OfferCardDetector.detect(listOf("UberX", "$ 8.500", "20 min", "10 km"), emptyList(), true) == null)
    check(OfferCardDetector.detect(listOf("Ganancias UberX $ 8.500 20 min 10 km"), emptyList(), true) == null)
    check(OfferCardDetector.detect(listOf("UberX $ 1.200/km 20 min 10 km"), emptyList(), true) == null)
    check(OfferCardDetector.detect(listOf("UberX $ 8.500 10 km"), emptyList(), true) == null)
    check(OfferCardDetector.detect(listOf(card), emptyList(), false) == null)
    check(OfferCardDetector.isAcceptActionText("Aceptar viaje, botón"))
    check(!OfferCardDetector.isAcceptActionText("Cómo aceptar más viajes"))
    // Fixture de la tarjeta observada: solo importes y tramos, sin ubicaciones.
    val exclusive = listOf(
        "UberX", "Exclusiva", "3.400\u00a0ARS", "944 ARS/km est.", "★ 5,00 (2)",
        "5 min (1.2 km)", "1 destino", "13 min (2.4 km)"
    )
    val expectedExclusive = ParsedTripData(3400f, 3.6f, 18f, 1.2f)
    for (layout in listOf(exclusive, listOf(exclusive.joinToString(" ")), exclusive + "Aceptar")) {
        val parsed = checkNotNull(OfferCardDetector.detect(layout, emptyList(), true))
        check(parsed.tarifa == expectedExclusive.tarifa)
        check(kotlin.math.abs(parsed.kmTotales - expectedExclusive.kmTotales) < 0.001f)
        check(parsed.minutosTotales == 18f && parsed.kmRecogida == 1.2f)
    }
    check(OfferCardDetector.detect(exclusive - "3.400\u00a0ARS", emptyList(), true) == null)
    check(OfferCardDetector.detect(exclusive - "13 min (2.4 km)", emptyList(), true) == null)
    check(OfferCardDetector.detect(exclusive + "2.000 ARS", emptyList(), true) == null)
    check(OfferCardDetector.detect(exclusive + exclusive, emptyList(), true) == null)
    check(OfferCardDetector.detect(exclusive + "+3.355 ARS", emptyList(), true)?.tarifa == 3400f)
    println("OK: detección genérica, UberX Exclusiva, nodos separados, bloque único y rechazo de ambigüedad")
}
