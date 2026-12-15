package com.personal.rentabilidad

internal data class ImageReadShape(val product: Boolean, val fares: Int, val legs: Int,
    val minuteFields: Int, val distanceFields: Int, val tokenPattern: String)

internal class ImageScanDiagnostics {
    var session = "SIN SESIÓN"
    var lastRead = "sin lecturas"
    var frames = 0
    var skippedFocus = 0
    var uberFrames = 0
    var ocrResults = 0
    var textResults = 0
    var errors = 0
    var offers = 0
    var overlayRequests = 0
    private var framesWithProduct = 0
    private var maxFares = 0
    private var maxLegs = 0
    private var best: ImageReadShape? = null

    fun observe(shape: ImageReadShape) {
        if (shape.product) framesWithProduct++
        maxFares = maxOf(maxFares, shape.fares)
        maxLegs = maxOf(maxLegs, shape.legs)
        fun score(s: ImageReadShape) = s.legs.coerceAtMost(3) * 100 +
            s.minuteFields.coerceAtMost(4) * 10 + s.distanceFields.coerceAtMost(4)
        if (shape.product && shape.fares > 0 && (best == null || score(shape) >= score(best!!))) best = shape
    }

    fun report(): String = "Escáner: $session\n" +
        "Imágenes: $frames | Fuera de Uber o no visibles: $skippedFocus | Enviadas al lector: $uberFrames\n" +
        "Leídas: $ocrResults | Con texto: $textResults | Errores: $errors\n" +
        "Imágenes con tipo de Uber: $framesWithProduct | Máx. importes: $maxFares | Máx. tramos: $maxLegs\n" +
        (best?.let { "Campos en una misma imagen: min=${it.minuteFields} dist=${it.distanceFields} | Patrón: ${it.tokenPattern.ifBlank { "sin pares" }}\n" } ?: "") +
        "Ofertas completas: $offers | Ventanas solicitadas: $overlayRequests\n" +
        "Última lectura: $lastRead"
}
