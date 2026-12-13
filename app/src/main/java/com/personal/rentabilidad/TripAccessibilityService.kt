package com.personal.rentabilidad

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat

/**
 * Servicio de accesibilidad que lee las tarjetas de solicitud de viaje de Uber Driver y DiDi Conductor
 * para calcular la rentabilidad en tiempo real.
 */
class TripAccessibilityService : AccessibilityService() {

    private val configManager: ConfigManager by lazy { ConfigManager(this) }
    private var lastTriggerTimeMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "Servicio de accesibilidad SoyRentable conectado")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!configManager.detectorEnabled) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            return
        }

        // Se leen TODAS las ventanas de Uber/DiDi (no solo la ventana activa),
        // porque la tarjeta de oferta a veces se dibuja en una ventana aparte.
        val windowsTexts = collectTextsPerWindow()
        if (windowsTexts.isEmpty()) return

        val allTexts = windowsTexts.flatMap { it.second }
        if (allTexts.isEmpty()) return

        if (configManager.debugMode) {
            val joined = allTexts.joinToString(" | ")
            Log.d(TAG, "Textos extraídos (${event.packageName}): $joined")
            configManager.lastDebugInfo = "[${event.packageName}] $joined"
        }

        var parsed: Pair<String, ParsedTripData>? = null
        var offerDebug: String? = null

        for ((pkg, texts) in windowsTexts) {
            val hasDistance = texts.any { TripTextParser.containsDistance(it) }
            var trip = TripTextParser.parse(texts)

            // Si el monto y el "ARS" vienen en nodos separados, unirlos con
            // espacio permite detectarlos como "2.505 ARS".
            if (trip == null && hasDistance) {
                trip = TripTextParser.parse(listOf(texts.joinToString(" ")))
            }

            val joined = texts.joinToString(" | ")

            if (offerDebug == null && hasDistance) {
                val summary = if (trip == null) {
                    "SIN PARSEAR (falta tarifa, km o minutos)"
                } else {
                    "tarifa=${trip.tarifa} km=${trip.kmTotales} " +
                        "min=${trip.minutosTotales} recogida=${trip.kmRecogida}"
                }
                offerDebug = "[$pkg] $summary\n$joined"
            }

            if (parsed == null && trip != null) {
                parsed = pkg to trip
            }
        }

        // Esta captura se conserva aunque después la app vuelva al inicio.
        if (configManager.debugMode && offerDebug != null) {
            configManager.lastOfferDebugInfo = offerDebug
        }

        val parsedTrip = parsed?.second ?: return

        val now = System.currentTimeMillis()
        if (now - lastTriggerTimeMs < COOLDOWN_MS) {
            return
        }
        lastTriggerTimeMs = now

        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Permiso de superposición no concedido; no se puede mostrar overlay.")
            return
        }

        val result = ProfitCalculator.calculate(
            tarifa = parsedTrip.tarifa,
            kmTotales = parsedTrip.kmTotales,
            minutosTotales = parsedTrip.minutosTotales,
            config = configManager,
            kmRecogida = parsedTrip.kmRecogida
        )

        val intent = Intent(this, OverlayService::class.java).apply {
            putExtra(OverlayService.EXTRA_TARIFA, result.tarifa)
            putExtra(OverlayService.EXTRA_KM_TOTALES, result.kmTotales)
            putExtra(OverlayService.EXTRA_MINUTOS_TOTALES, result.minutosTotales)
            putExtra(OverlayService.EXTRA_GANANCIA_NETA, result.gananciaNeta)
            putExtra(OverlayService.EXTRA_PESOS_KM, result.pesosPorKmNeto)
            putExtra(OverlayService.EXTRA_PESOS_HORA, result.pesosPorHoraNeto)
            putExtra(OverlayService.EXTRA_STATUS, result.status.name)
            putExtra(OverlayService.EXTRA_KM_RECOGIDA, result.kmRecogida ?: -1f)
            putExtra(OverlayService.EXTRA_EXCEDE_RECOGIDA, result.excedeMaxRecogida)
        }

        ContextCompat.startForegroundService(this, intent)
    }

    override fun onInterrupt() {
        Log.w(TAG, "Servicio de accesibilidad interrumpido")
    }

    /**
     * Junta los textos de cada ventana de Uber/DiDi por separado. Así la
     * tarjeta de oferta no se mezcla con los textos de la pantalla de fondo.
     * La ventana activa se procesa primero.
     */
    private fun collectTextsPerWindow(): List<Pair<String, List<String>>> {
        val result = mutableListOf<Pair<String, List<String>>>()
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        val ordered = windowList.sortedByDescending {
            if (it.isActive || it.isFocused) 1 else 0
        }

        for (window in ordered) {
            try {
                val root = window.root ?: continue
                try {
                    val pkg = root.packageName?.toString().orEmpty()
                    if (!isRideApp(pkg)) continue

                    val texts = mutableListOf<String>()
                    collectVisibleTexts(root, texts)
                    if (texts.isNotEmpty()) {
                        result.add(pkg to texts)
                    }
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            } finally {
                @Suppress("DEPRECATION")
                window.recycle()
            }
        }

        // Respaldo por si el sistema no devuelve la lista de ventanas.
        if (result.isEmpty()) {
            val root = rootInActiveWindow ?: return result
            try {
                val pkg = root.packageName?.toString().orEmpty()
                if (isRideApp(pkg)) {
                    val texts = mutableListOf<String>()
                    collectVisibleTexts(root, texts)
                    if (texts.isNotEmpty()) result.add(pkg to texts)
                }
            } finally {
                @Suppress("DEPRECATION")
                root.recycle()
            }
        }

        return result
    }

    private fun isRideApp(pkg: String): Boolean =
        pkg == UBER_PACKAGE || pkg == DIDI_PACKAGE

    private fun collectVisibleTexts(node: AccessibilityNodeInfo, out: MutableList<String>) {
        if (!node.isVisibleToUser) return

        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { desc ->
            if (out.lastOrNull() != desc) {
                out.add(desc)
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                collectVisibleTexts(child, out)
            } finally {
                @Suppress("DEPRECATION")
                child.recycle()
            }
        }
    }

    companion object {
        private const val TAG = "SoyRentableA11y"
        private const val COOLDOWN_MS = 4000L
        private const val UBER_PACKAGE = "com.ubercab.driver"
        private const val DIDI_PACKAGE = "com.didiglobal.driver"
    }
}

data class ParsedTripData(
    val tarifa: Float,
    val kmTotales: Float,
    val minutosTotales: Float,
    val kmRecogida: Float? = null
)

/**
 * Analizador de textos extraídos mediante expresiones regulares para detectar tarifa, km y minutos.
 */
object TripTextParser {

    // Monto con separadores de miles y/o decimales (4.500, 4.500,50, 4500,50)
    private const val AMOUNT =
        """[0-9]{1,3}(?:[.,][0-9]{3})*(?:[.,][0-9]{1,2})?|[0-9]+(?:[.,][0-9]{1,2})?"""

    // Soporta "$ 4.500", "AR$ 4.500", "ARS 4.500", "$4500,50",
    // "4.500 ARS", "4.500,00ARS" y también "+2.505 ARS" (oferta/ganancia).
    private val FARE_PREFIX_REGEX = Regex(
        """(?<![\d.,])(?:AR?S?\s*)?\$\s*($AMOUNT)(?![\d])""",
        RegexOption.IGNORE_CASE
    )

    private val FARE_SUFFIX_REGEX = Regex(
        """(?<![\d.,])($AMOUNT)\s*ARS\b""",
        RegexOption.IGNORE_CASE
    )

    private val FARE_ARS_PREFIX_REGEX = Regex(
        """\bARS\s*($AMOUNT)(?![\d])""",
        RegexOption.IGNORE_CASE
    )

    private val KM_REGEX = Regex(
        """(?<![\d.,])(\d+(?:[.,]\d+)?)\s*km\b(?!\s*/)""",
        RegexOption.IGNORE_CASE
    )

    private val METERS_REGEX = Regex(
        """(?<![\d.,])(\d+)\s*(?:mts?|metros?|m)\b(?!in)""",
        RegexOption.IGNORE_CASE
    )

    // Acepta "15 min", "2,5 min" y rangos como "1-3 min" (toma el valor mayor).
    private val MIN_REGEX = Regex(
        """(?<![\d.,])(\d+(?:[.,]\d+)?)(?:\s*[-–]\s*(\d+(?:[.,]\d+)?))?\s*(?:min(?:s|uto(?:s)?)?)\b""",
        RegexOption.IGNORE_CASE
    )

    /** Indica si un texto contiene una distancia (km o metros). */
    internal fun containsDistance(text: String): Boolean =
        KM_REGEX.containsMatchIn(text) || METERS_REGEX.containsMatchIn(text)

    fun parse(texts: List<String>): ParsedTripData? {
        val fares = mutableListOf<Float>()
        val distancesKm = mutableListOf<Float>()
        var totalMin = 0f
        var foundMin = false

        for (text in texts) {
            listOf(FARE_PREFIX_REGEX, FARE_SUFFIX_REGEX, FARE_ARS_PREFIX_REGEX).forEach { regex ->
                regex.findAll(text).forEach { match ->
                    parseMoneyAmount(match.groupValues[1])?.let { amount ->
                        if (amount > 0f) fares.add(amount)
                    }
                }
            }

            KM_REGEX.findAll(text).forEach { match ->
                parseDecimalNumber(match.groupValues[1])?.let { km ->
                    if (km > 0f) {
                        distancesKm.add(km)
                    }
                }
            }

            METERS_REGEX.findAll(text).forEach { match ->
                match.groupValues[1].toFloatOrNull()?.let { meters ->
                    if (meters > 0f) {
                        distancesKm.add(meters / 1000f)
                    }
                }
            }

            MIN_REGEX.findAll(text).forEach { match ->
                // En un rango "1-3 min" se toma el extremo mayor (3).
                val raw = match.groupValues.getOrNull(2)
                    ?.takeIf { it.isNotBlank() }
                    ?: match.groupValues[1]
                parseDecimalNumber(raw)?.let { mins ->
                    if (mins > 0f) {
                        totalMin += mins
                        foundMin = true
                    }
                }
            }
        }

        val tarifa = fares.maxOrNull() ?: return null
        val totalKm = distancesKm.sum()
        if (distancesKm.isEmpty() || totalKm <= 0f) return null
        if (!foundMin || totalMin <= 0f) return null

        // Si hay 2 o más distancias, la primera corresponde al trayecto hasta el pasajero
        val kmRecogida = if (distancesKm.size >= 2) distancesKm.first() else null

        return ParsedTripData(
            tarifa = tarifa,
            kmTotales = totalKm,
            minutosTotales = totalMin,
            kmRecogida = kmRecogida
        )
    }

    internal fun parseMoneyAmount(raw: String): Float? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return null

        val hasDot = cleaned.contains('.')
        val hasComma = cleaned.contains(',')

        val normalized = when {
            hasDot && hasComma -> {
                // Ej: 4.500,50 -> 4500.50
                cleaned.replace(".", "").replace(",", ".")
            }
            hasComma -> {
                val afterComma = cleaned.substringAfterLast(',')
                if (afterComma.length == 3 && cleaned.count { it == ',' } >= 1) {
                    // Ej: 4,500 -> separador de miles
                    cleaned.replace(",", "")
                } else {
                    // Ej: 4500,50 -> separador decimal
                    cleaned.replace(",", ".")
                }
            }
            hasDot -> {
                val afterDot = cleaned.substringAfterLast('.')
                if (afterDot.length == 3) {
                    // Ej: 4.500 -> separador de miles
                    cleaned.replace(".", "")
                } else {
                    // Ej: 450.50 -> separador decimal
                    cleaned
                }
            }
            else -> cleaned
        }

        return normalized.toFloatOrNull()
    }

    internal fun parseDecimalNumber(raw: String): Float? {
        return raw.trim().replace(",", ".").toFloatOrNull()
    }
}
