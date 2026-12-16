package com.personal.rentabilidad

/** Tempo mínimo de muestreo, sin sumar una segunda espera cuando termina el OCR. */
internal class ImageScanCadence(private val intervalMs: Long = 225L) {
    private var lastSampledAt: Long? = null
    fun waitMs(now: Long): Long = lastSampledAt?.let { (intervalMs - (now - it)).coerceAtLeast(0) } ?: 0L
    fun sampledAt(now: Long) { lastSampledAt = now }
}
