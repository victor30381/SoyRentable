package com.personal.rentabilidad

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Servicio de accesibilidad que lee las tarjetas de solicitud de viaje de Uber Driver y DiDi Conductor
 * para calcular la rentabilidad en tiempo real.
 */
class TripAccessibilityService : AccessibilityService() {

    private val configManager: ConfigManager by lazy { ConfigManager(this) }
    private var lastTriggerTimeMs: Long = 0L
    private var lastTriggerWindowInfo: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "Servicio de accesibilidad SoyRentable conectado")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!configManager.detectorEnabled) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }

        // Los cambios de ventana se procesan siempre (pueden venir sin
        // packageName); el resto solo si el evento es de Uber o DiDi.
        val eventPkg = event.packageName?.toString()
        if (eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            eventPkg != null &&
            !isRideApp(eventPkg)
        ) {
            return
        }

        // Se leen TODAS las ventanas de Uber/DiDi (no solo la ventana activa),
        // porque la tarjeta de oferta a veces se dibuja en una ventana aparte.
        val windowsTexts = collectTextsPerWindow()
        if (windowsTexts.isEmpty()) return

        val allTexts = windowsTexts.flatMap { it.texts }
        if (allTexts.isEmpty()) return

        if (configManager.debugMode) {
            val joined = allTexts.joinToString(" | ")
            Log.d(TAG, "Textos extraídos (${event.packageName}): $joined")
            configManager.lastDebugInfo = "[${event.packageName}] $joined"
        }

        var parsedTrip: ParsedTripData? = null
        var parsedWindowInfo: String? = null
        var offerDebug: String? = null

        for (windowText in windowsTexts) {
            val texts = windowText.texts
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
                    "SIN PARSEAR (falta tarifa o km)"
                } else {
                    val tiempo = if (trip.tieneTiempo) {
                        "${trip.minutosTotales} min"
                    } else {
                        "sin datos"
                    }
                    "tarifa=${trip.tarifa} km=${trip.kmTotales} " +
                        "tiempo=$tiempo recogida=${trip.kmRecogida}"
                }
                offerDebug = "${windowText.info}\n$summary\n$joined"
            }

            // La pantalla "Oportunidades" (lista) no es la ventana emergente
            // del viaje: se registra para depuración, pero no muestra tarjeta.
            val pareceListaOportunidades =
                texts.any { it.contains("Oportunidades", ignoreCase = true) } &&
                    texts.none { it.contains("Aceptar", ignoreCase = true) }

            if (parsedTrip == null && trip != null && !pareceListaOportunidades) {
                parsedTrip = trip
                parsedWindowInfo = windowText.info
            }
        }

        // Estas capturas se conservan aunque después la app vuelva al inicio.
        if (configManager.debugMode && offerDebug != null) {
            configManager.lastOfferDebugInfo = offerDebug
            appendOfferHistory(offerDebug)
        }

        val trip = parsedTrip ?: return

        val now = System.currentTimeMillis()
        if (parsedWindowInfo == lastTriggerWindowInfo &&
            now - lastTriggerTimeMs < COOLDOWN_MS
        ) {
            return
        }
        lastTriggerTimeMs = now
        lastTriggerWindowInfo = parsedWindowInfo

        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Permiso de superposición no concedido; no se puede mostrar overlay.")
            return
        }

        val result = ProfitCalculator.calculate(
            tarifa = trip.tarifa,
            kmTotales = trip.kmTotales,
            minutosTotales = trip.minutosTotales,
            config = configManager,
            kmRecogida = trip.kmRecogida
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
            putExtra(OverlayService.EXTRA_TIENE_TIEMPO, result.tieneTiempo)
        }

        ContextCompat.startForegroundService(this, intent)
    }

    override fun onInterrupt() {
        Log.w(TAG, "Servicio de accesibilidad interrumpido")
    }

    private data class WindowTexts(
        val pkg: String,
        val texts: List<String>,
        val info: String
    )

    /**
     * Junta los textos de cada ventana de Uber/DiDi por separado. Así la
     * tarjeta de oferta no se mezcla con los textos de la pantalla de fondo.
     * La ventana activa se procesa primero.
     */
    private fun collectTextsPerWindow(): List<WindowTexts> {
        val result = mutableListOf<WindowTexts>()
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
                        val info = buildString {
                            append("pkg=$pkg")
                            append(" active=${window.isActive}")
                            append(" focused=${window.isFocused}")
                            append(" tipo=${window.type}")
                            window.title?.toString()?.takeIf { it.isNotBlank() }?.let {
                                append(" titulo=$it")
                            }
                            append(" textos=${texts.size}")
                        }
                        result.add(WindowTexts(pkg, texts, info))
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
                    if (texts.isNotEmpty()) {
                        result.add(
                            WindowTexts(
                                pkg,
                                texts,
                                "pkg=$pkg (ventana activa de respaldo) textos=${texts.size}"
                            )
                        )
                    }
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

    private fun appendOfferHistory(entry: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val newEntry = "[$timestamp] $entry"

        fun textOnly(value: String): String = value.substringAfter("] ", "")

        val current = configManager.lastOfferHistory
        val entries = if (current.isBlank()) {
            mutableListOf()
        } else {
            current.split(HISTORY_SEPARATOR).toMutableList()
        }

        if (entries.firstOrNull()?.let { textOnly(it) } == textOnly(newEntry)) {
            return
        }

        entries.add(0, newEntry)
        while (entries.size > MAX_OFFER_HISTORY) {
            entries.removeAt(entries.lastIndex)
        }
        configManager.lastOfferHistory = entries.joinToString(HISTORY_SEPARATOR)
    }

    private fun collectVisibleTexts(node: AccessibilityNodeInfo, out: MutableList<String>) {
        if (!node.isVisibleToUser) return

        node.text?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() && it !in out }
            ?.let { out.add(it) }
        node.contentDescription?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() && it !in out }
            ?.let { out.add(it) }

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
        private const val MAX_OFFER_HISTORY = 5
        private const val HISTORY_SEPARATOR = "\n----\n"
    }
}

data class ParsedTripData(
    val tarifa: Float,
    val kmTotales: Float,
    val minutosTotales: Float,
    val kmRecogida: Float? = null,
    val tieneTiempo: Boolean = minutosTotales > 0f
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
        // 1) Oferta completa en un solo nodo, por ejemplo:
        //    "12.248,00 ARS, 6.8 km Uber X"
        for (text in texts) {
            parseAggregate(listOf(text))?.let { return it }
        }

        // 2) Oferta repartida en varios nodos.
        return parseAggregate(texts)
    }

    private fun parseAggregate(texts: List<String>): ParsedTripData? {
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

        val tieneTiempo = foundMin && totalMin > 0f

        // Si hay 2 o más distancias, la primera corresponde al trayecto hasta el pasajero
        val kmRecogida = if (distancesKm.size >= 2) distancesKm.first() else null

        return ParsedTripData(
            tarifa = tarifa,
            kmTotales = totalKm,
            minutosTotales = if (tieneTiempo) totalMin else 0f,
            kmRecogida = kmRecogida,
            tieneTiempo = tieneTiempo
        )
    }

    internal fun parseMoneyAmount(raw: String): Float? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return null

        val hasDot = cleaned.contains('.')
        val hasComma = cleaned.contains(',')

        val normalized = when {
            hasDot && hasComma -> {
                if (cleaned.lastIndexOf(',') > cleaned.lastIndexOf('.')) {
                    // Formato argentino: 4.500,50 -> 4500.50
                    cleaned.replace(".", "").replace(",", ".")
                } else {
                    // Formato con coma de miles: 1,061.00 -> 1061.00
                    cleaned.replace(",", "")
                }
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
