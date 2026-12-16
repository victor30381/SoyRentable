package com.personal.rentabilidad

fun main() {
    val cadence = ImageScanCadence()
    check(cadence.waitMs(1000) == 0L) // first frame immediate
    cadence.sampledAt(1000)
    check(cadence.waitMs(1010) == 215L)
    check(cadence.waitMs(1215) == 10L) // only the remaining pause
    check(cadence.waitMs(1225) == 0L)
    check(cadence.waitMs(1450) == 0L) // slow OCR: pending frame can start immediately
    cadence.sampledAt(1450)
    check(cadence.waitMs(1520) == 155L)
    check(cadence.waitMs(1675) == 0L)
    val rapid = ImageScanCadence(225)
    var accepted = 0
    for (t in 0L..1000L step 5) {
        if (rapid.waitMs(t) == 0L) {
            rapid.sampledAt(t)
            accepted++
        }
    }
    check(accepted == 5) // caps even a very fast producer
    println("Cadencia correcta: primer fotograma inmediato, separación mínima 225 ms, sin espera extra tras OCR lento.")
}
