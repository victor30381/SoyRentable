package com.personal.rentabilidad

fun main() {
    val scanner = ImageScanDiagnostics()
    scanner.session = "ACTIVO"
    scanner.frames = 3
    scanner.skippedFocus = 2
    scanner.uberFrames = 1
    scanner.ocrResults = 1
    scanner.textResults = 1
    val text = listOf("UberX Exclusiva", "3.400 ARS", "DIRECCIÓN DE PRUEBA", "5 min (1.2 km)", "13 min (2.4 km)")
    scanner.observe(UberImageOffer.shape(text))
    check(UberImageOffer.parse(text) != null)
    scanner.lastRead = "OCR_VENTANA_SOLICITADA"
    scanner.offers = 1
    scanner.overlayRequests = 1
    scanner.session = "APAGADO_MANUALMENTE"
    val report = scanner.report()
    check(report.contains("Escáner: APAGADO_MANUALMENTE"))
    check(report.contains("Última lectura: OCR_VENTANA_SOLICITADA"))
    check(report.contains("Máx. importes: 1 | Máx. tramos: 2"))
    check(!report.contains("DIRECCIÓN") && !report.contains("3.400") && !report.contains("2.4 km"))
    println("OCR report survives stop; private text and amounts excluded.")
}
