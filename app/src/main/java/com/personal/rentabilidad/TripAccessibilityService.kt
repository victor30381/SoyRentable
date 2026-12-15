package com.personal.rentabilidad

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import java.io.File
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
    private var lastTriggerTripKey: String? = null
    private var lastContentCheckMs: Long = 0L
    private var lastDebugRideLogMs: Long = 0L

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

        // Los cambios de estado/ventana se procesan siempre (pueden venir de
        // otra app o sin packageName); el contenido solo de Uber/DiDi.
        val eventPkg = event.packageName?.toString()
        val isRideEventPkg = eventPkg != null && isRideApp(eventPkg)
        if (isRideEventPkg) {
            configManager.uberEventsCount = configManager.uberEventsCount + 1
        }

        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (eventPkg != null && !isRideApp(eventPkg)) {
                return
            }
            val nowMs = System.currentTimeMillis()
            val deltaMs = nowMs - lastContentCheckMs
            if (deltaMs < CONTENT_THROTTLE_MS) {
                if (isRideEventPkg) {
                    appendDiagLog("${nowTimestampMs()} | ${eventTypeName(eventType)} | pkg=$eventPkg | THROTTLED (${deltaMs}ms)")
                }
                return
            }
            lastContentCheckMs = nowMs
        }

        // Se leen TODAS las ventanas (la ventana activa puede ser el modal).
        val windowsTexts = collectTextsPerWindow().toMutableList()

        // Respaldo con event.source y event.text por si el árbol de windows
        // no incluyó todavía los nodos recién agregados del modal.
        if (eventPkg != packageName) {
            val sourceTexts = collectFromEventSource(event)
            if (sourceTexts.isNotEmpty()) {
                windowsTexts.add(
                    WindowTexts(
                        pkg = eventPkg.orEmpty(),
                        texts = sourceTexts,
                        info = "pkg=${eventPkg ?: "null"} (event.source) textos=${sourceTexts.size}",
                        isActive = true,
                        isFocused = true
                    )
                )
            }
        }
        val rideWindowsAll = windowsTexts.filter { isRideApp(it.pkg) }
        val totalRideTextNodes = rideWindowsAll.sumOf { it.texts.size }
        if (isRideEventPkg || rideWindowsAll.isNotEmpty()) {
            if (!isRideEventPkg) {
                configManager.uberEventsCount = configManager.uberEventsCount + 1
            }
            appendDiagLog(
                "${nowTimestampMs()} | ${eventTypeName(eventType)} | pkg=${eventPkg ?: "null"} | " +
                    "ventanasRide=${rideWindowsAll.size} | nodosTexto=$totalRideTextNodes"
            )
        }

        for (rw in rideWindowsAll) {
            if (containsAcceptKeyword(rw.texts)) {
                configManager.acceptWindowsCount = configManager.acceptWindowsCount + 1
                val snapshot = formatAcceptSnapshot(eventType, eventPkg, rw)
                appendAcceptSnapshot(snapshot)
                appendDiagLog("SNAPSHOT_ACEPTAR\n$snapshot")
            }
        }

        if (configManager.debugMode) {
            configManager.lastWindowsDebugInfo = buildString {
                append("evento=$eventType pkg=${eventPkg ?: "null"}")
                if (windowsTexts.isEmpty()) {
                    append(" || sin ventanas legibles")
                } else {
                    windowsTexts.forEach { append(" || ${it.info}") }
                }
            }

            val tieneDistancia = windowsTexts.any { w ->
                w.texts.any { TripTextParser.containsDistance(it) }
            }
            val tieneTarifaOAccion = windowsTexts.any { w ->
                isRideApp(w.pkg) && w.texts.any {
                    it.contains("$") || it.contains("ARS", ignoreCase = true) ||
                        it.contains("Aceptar", ignoreCase = true) ||
                        it.contains("Solicitar", ignoreCase = true) ||
                        it.contains("Confirmar", ignoreCase = true) ||
                        it.contains("Me interesa", ignoreCase = true)
                }
            }
            val rideWindows = windowsTexts.filter { isRideApp(it.pkg) }
            val esCambioDeVentana =
                eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
                    eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            val rideLogPorTiempo = rideWindows.isNotEmpty() &&
                (System.currentTimeMillis() - lastDebugRideLogMs >= DEBUG_RIDE_LOG_INTERVAL_MS)

            if (rideWindows.isNotEmpty() && (tieneDistancia || tieneTarifaOAccion || esCambioDeVentana || rideLogPorTiempo)) {
                if (rideLogPorTiempo) {
                    lastDebugRideLogMs = System.currentTimeMillis()
                }
                appendEventHistory(
                    buildEventHistoryEntry(eventType, eventPkg, rideWindows)
                )
            }
        }
        if (windowsTexts.isEmpty()) return

        val allTexts = windowsTexts.flatMap { it.texts }
        if (allTexts.isEmpty()) return

        val rideWindowsAll = windowsTexts.filter { isRideApp(it.pkg) }
        val totalRideTextNodes = rideWindowsAll.sumOf { it.texts.size }
        if (isRideEventPkg || rideWindowsAll.isNotEmpty()) {
            if (!isRideEventPkg) {
                configManager.uberEventsCount = configManager.uberEventsCount + 1
            }
            appendDiagLog(
                "${nowTimestampMs()} | ${eventTypeName(eventType)} | pkg=${eventPkg ?: "null"} | " +
                    "ventanasRide=${rideWindowsAll.size} | nodosTexto=$totalRideTextNodes"
            )
        }

        for (rw in rideWindowsAll) {
            if (containsAcceptKeyword(rw.texts)) {
                configManager.acceptWindowsCount = configManager.acceptWindowsCount + 1
                val snapshot = formatAcceptSnapshot(eventType, eventPkg, rw)
                appendAcceptSnapshot(snapshot)
                appendDiagLog("SNAPSHOT_ACEPTAR\n$snapshot")
            }
        }

        if (configManager.debugMode) {
            val joined = allTexts.joinToString(" | ")
            Log.d(TAG, "Textos extraídos (${event.packageName}): $joined")
            // Solo pisar la última captura si el evento involucra a Uber/DiDi.
            if (windowsTexts.any { isRideApp(it.pkg) }) {
                configManager.lastDebugInfo = "[${eventPkg ?: "null"}] $joined"
            }
        }

        var parsedTrip: ParsedTripData? = null
        var offerDebug: String? = null

        for (windowText in windowsTexts) {
            if (windowText.pkg == packageName) continue
            if (windowText.pkg == "com.android.chrome" ||
                windowText.pkg == "com.whatsapp" ||
                windowText.pkg == "com.android.intentresolver"
            ) continue

            val texts = windowText.texts
            val esRide = isRideApp(windowText.pkg)
            val pareceOfertaExterna = !esRide && texts.any {
                it.contains("Aceptar", ignoreCase = true) ||
                    it.contains("Me interesa", ignoreCase = true) ||
                    it.contains("ARS/km", ignoreCase = true) ||
                    it.contains("Uber", ignoreCase = true) ||
                    it.contains("DiDi", ignoreCase = true)
            }
            if (!esRide && !pareceOfertaExterna) continue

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

            if (parsedTrip == null && trip != null) {
                parsedTrip = trip
            }
        }

        // Estas capturas se conservan aunque después la app vuelva al inicio.
        if (configManager.debugMode && offerDebug != null) {
            configManager.lastOfferDebugInfo = offerDebug
            appendOfferHistory(offerDebug)
        }

        val trip = parsedTrip
        if (trip == null) {
            if (rideWindowsAll.any { containsAcceptKeyword(it.texts) }) {
                val msg = "${nowTimestampMs()} | PARSER_NULL en ventana con Aceptar"
                configManager.lastPipelineStatus = msg
                appendDiagLog(msg)
            }
            return
        }

        val tripKey = "${trip.tarifa}|${trip.kmTotales}|${trip.minutosTotales}|${trip.kmRecogida}"
        val now = System.currentTimeMillis()
        if (tripKey == lastTriggerTripKey &&
            now - lastTriggerTimeMs < COOLDOWN_MS
        ) {
            return
        }
        lastTriggerTimeMs = now
        lastTriggerTripKey = tripKey

        if (!Settings.canDrawOverlays(this)) {
            val msg = "${nowTimestampMs()} | SIN_PERMISO_OVERLAY"
            configManager.lastPipelineStatus = msg
            appendDiagLog(msg)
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

        try {
            ContextCompat.startForegroundService(this, intent)
            val msg = "${nowTimestampMs()} | OVERLAY_OK tarifa=${trip.tarifa} km=${trip.kmTotales} min=${trip.minutosTotales}"
            configManager.lastPipelineStatus = msg
            appendDiagLog(msg)
        } catch (t: Throwable) {
            val msg = "${nowTimestampMs()} | OVERLAY_ERROR ${t.javaClass.simpleName}: ${t.message}"
            configManager.lastPipelineStatus = msg
            appendDiagLog(msg)
            Log.e(TAG, "Error al iniciar OverlayService", t)
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Servicio de accesibilidad interrumpido")
    }

    private data class NodeDebugInfo(
        val className: String,
        val bounds: String,
        val text: String?,
        val contentDesc: String?
    )

    private data class WindowTexts(
        val pkg: String,
        val texts: List<String>,
        val info: String,
        val isActive: Boolean,
        val isFocused: Boolean,
        val nodes: List<NodeDebugInfo> = emptyList()
    )

    /**
     * Junta los textos de cada ventana, separados. La ventana activa puede ser
     * el modal del viaje (incluso de otra app), así que se lee completa.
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
                    if (pkg == packageName) continue

                    val ventanaActiva = window.isActive || window.isFocused
                    val esRide = isRideApp(pkg)
                    val esVentanaSistema = window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
                    if (!esRide && !ventanaActiva && !esVentanaSistema && !configManager.debugMode) continue

                    if (esRide || ventanaActiva) {
                        root.refresh()
                    }

                    val texts = mutableListOf<String>()
                    val nodes = if (esRide) mutableListOf<NodeDebugInfo>() else null
                    collectAllTexts(root, texts, nodes)

                    val info = buildString {
                        append("pkg=$pkg")
                        append(" active=${window.isActive}")
                        append(" focused=${window.isFocused}")
                        append(" tipo=${window.type}")
                        window.title?.toString()?.takeIf { it.isNotBlank() }?.let {
                            append(" titulo=$it")
                        }
                        append(" textos=${texts.size}")
                        if (!esRide) append(" (otra app)")
                    }
                    result.add(
                        WindowTexts(pkg, texts, info, window.isActive, window.isFocused, nodes.orEmpty())
                    )
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            } finally {
                @Suppress("DEPRECATION")
                window.recycle()
            }
        }

        // Respaldo si windows vino vacío o no trajo ninguna ventana de app/ride.
        if (result.none { isRideApp(it.pkg) || it.isActive }) {
            val root = rootInActiveWindow
            if (root != null) {
                try {
                    root.refresh()
                    val pkg = root.packageName?.toString().orEmpty()
                    if (pkg != packageName) {
                        val texts = mutableListOf<String>()
                        val nodes = if (isRideApp(pkg)) mutableListOf<NodeDebugInfo>() else null
                        collectAllTexts(root, texts, nodes)
                        if (texts.isNotEmpty()) {
                            result.add(
                                WindowTexts(
                                    pkg,
                                    texts,
                                    "pkg=$pkg (ventana activa de respaldo) textos=${texts.size}",
                                    true,
                                    true,
                                    nodes.orEmpty()
                                )
                            )
                        }
                    }
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
        }

        return result
    }

    private fun collectFromEventSource(event: AccessibilityEvent): List<String> {
        val out = mutableListOf<String>()
        event.text.forEach { cs ->
            cs?.toString()?.trim()?.takeIf { it.isNotEmpty() && it !in out }?.let { out.add(it) }
        }
        val source = event.source
        if (source != null) {
            try {
                source.refresh()
                collectAllTexts(source, out)
            } finally {
                @Suppress("DEPRECATION")
                source.recycle()
            }
        }
        return out
    }

    private fun collectAllTexts(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        nodesOut: MutableList<NodeDebugInfo>? = null
    ) {
        if (out.size >= MAX_TEXTS_PER_WINDOW) return

        val textStr = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val descStr = node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        if (textStr != null && textStr !in out) out.add(textStr)
        if (descStr != null && descStr !in out) out.add(descStr)

        if (nodesOut != null && (textStr != null || descStr != null) && nodesOut.size < MAX_SNAPSHOT_NODES) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val cls = node.className?.toString()?.substringAfterLast('.') ?: "?"
            nodesOut.add(
                NodeDebugInfo(
                    className = cls,
                    bounds = "[${rect.left},${rect.top},${rect.right},${rect.bottom}]",
                    text = textStr,
                    contentDesc = descStr
                )
            )
        }

        for (i in 0 until node.childCount) {
            if (out.size >= MAX_TEXTS_PER_WINDOW) break
            val child = node.getChild(i) ?: continue
            try {
                collectAllTexts(child, out, nodesOut)
            } finally {
                @Suppress("DEPRECATION")
                child.recycle()
            }
        }
    }

    private fun isRideApp(pkg: String): Boolean =
        pkg == UBER_PACKAGE || pkg == DIDI_PACKAGE

    private fun containsAcceptKeyword(texts: List<String>): Boolean =
        texts.any {
            it.contains("Aceptar", ignoreCase = true) ||
                it.contains("Seleccionar", ignoreCase = true) ||
                it.contains("Accept", ignoreCase = true)
        }

    private fun formatAcceptSnapshot(
        eventType: Int,
        eventPkg: String?,
        rw: WindowTexts
    ): String = buildString {
        append("[${nowTimestampMs()}] ${eventTypeName(eventType)} eventPkg=${eventPkg ?: "null"} | ${rw.info}")
        if (rw.nodes.isEmpty()) {
            append("\n  (sin nodos con clase/bounds; textos=${rw.texts.joinToString(" | ")})")
        } else {
            for (n in rw.nodes) {
                append("\n  ${n.className} ${n.bounds}")
                if (n.text != null) append(" text=\"${n.text}\"")
                if (n.contentDesc != null) append(" desc=\"${n.contentDesc}\"")
            }
        }
    }

    private fun appendAcceptSnapshot(snapshot: String) {
        val current = configManager.acceptSnapshots
        val entries = if (current.isBlank()) {
            mutableListOf()
        } else {
            current.split(HISTORY_SEPARATOR).toMutableList()
        }
        fun bodyOnly(v: String): String = v.substringAfter("] ", v)
        if (entries.firstOrNull()?.let { bodyOnly(it) } == bodyOnly(snapshot)) {
            return
        }
        entries.add(0, snapshot)
        while (entries.size > MAX_ACCEPT_SNAPSHOTS) {
            entries.removeAt(entries.lastIndex)
        }
        configManager.acceptSnapshots = entries.joinToString(HISTORY_SEPARATOR)
    }

    private fun appendDiagLog(line: String) {
        Log.d(TAG, line)
        runCatching {
            val file = File(filesDir, DIAG_LOG_FILE)
            if (file.exists() && file.length() > MAX_LOG_BYTES) {
                val tail = file.readText().takeLast((MAX_LOG_BYTES / 2).toInt())
                file.writeText(tail + "\n")
            }
            file.appendText(line + "\n")
        }
    }

    private fun nowTimestampMs(): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())

    private fun eventTypeName(eventType: Int): String = when (eventType) {
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "CONTENT_CHANGED"
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "STATE_CHANGED"
        AccessibilityEvent.TYPE_WINDOWS_CHANGED -> "WINDOWS_CHANGED"
        else -> "EVENT_$eventType"
    }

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

    private fun buildEventHistoryEntry(
        eventType: Int,
        eventPkg: String?,
        windows: List<WindowTexts>
    ): String = buildString {
        append("evento=$eventType pkg=${eventPkg ?: "null"}")
        for (w in windows.take(6)) {
            append("\n  ${w.info}")
            if (w.texts.isNotEmpty()) {
                append("\n  texto: ${w.texts.joinToString(" | ").take(1200)}")
            }
        }
    }

    private fun appendEventHistory(entry: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val newEntry = "[$timestamp] $entry"

        fun textOnly(value: String): String = value.substringAfter("] ", "")

        val current = configManager.lastEventHistory
        val entries = if (current.isBlank()) {
            mutableListOf()
        } else {
            current.split(HISTORY_SEPARATOR).toMutableList()
        }

        if (entries.firstOrNull()?.let { textOnly(it) } == textOnly(newEntry)) {
            return
        }

        entries.add(0, newEntry)
        while (entries.size > MAX_EVENT_HISTORY) {
            entries.removeAt(entries.lastIndex)
        }
        configManager.lastEventHistory = entries.joinToString(HISTORY_SEPARATOR)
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
        private const val CONTENT_THROTTLE_MS = 80L
        private const val DEBUG_RIDE_LOG_INTERVAL_MS = 1000L
        private const val MAX_TEXTS_PER_WINDOW = 800
        private const val MAX_SNAPSHOT_NODES = 300
        private const val UBER_PACKAGE = "com.ubercab.driver"
        private const val DIDI_PACKAGE = "com.didiglobal.driver"
        private const val MAX_OFFER_HISTORY = 5
        private const val MAX_EVENT_HISTORY = 10
        private const val MAX_ACCEPT_SNAPSHOTS = 5
        private const val HISTORY_SEPARATOR = "\n----\n"
        private const val DIAG_LOG_FILE = "soyrentable_diag.log"
        private const val MAX_LOG_BYTES = 200_000L

        fun readDiagLog(context: Context, maxChars: Int = 8000): String = runCatching {
            val file = File(context.filesDir, DIAG_LOG_FILE)
            if (!file.exists()) {
                ""
            } else {
                val content = file.readText()
                if (content.length <= maxChars) content else "...\n" + content.takeLast(maxChars)
            }
        }.getOrDefault("")

        fun clearDiagLog(context: Context) {
            runCatching {
                File(context.filesDir, DIAG_LOG_FILE).delete()
            }
        }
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
        """(?<![\d.,])($AMOUNT)\s*ARS\b(?!\s*/\s*km)""",
        RegexOption.IGNORE_CASE
    )

    private val FARE_ARS_PREFIX_REGEX = Regex(
        """\bARS\s*($AMOUNT)(?![\d])""",
        RegexOption.IGNORE_CASE
    )

    private val KM_REGEX = Regex(
        """(?<![\d.,])(\d+(?:[.,]\d+)?)\s*km\b(?!\s*/\s*h\b)""",
        RegexOption.IGNORE_CASE
    )

    private val METERS_REGEX = Regex(
        """(?<![\d.,])(\d+)\s*(?:mts?|metros?|m)\b(?!in|es|/)""",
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
        val surgeFares = mutableListOf<Float>()
        val distancesKm = mutableListOf<Float>()
        var totalMin = 0f
        var foundMin = false

        for (text in texts) {
            listOf(FARE_PREFIX_REGEX, FARE_SUFFIX_REGEX, FARE_ARS_PREFIX_REGEX).forEach { regex ->
                regex.findAll(text).forEach { match ->
                    parseMoneyAmount(match.groupValues[1])?.let { amount ->
                        if (amount > 0f) {
                            val prefixStart = (match.range.first - 2).coerceAtLeast(0)
                            val nearPrefix = text.substring(prefixStart, match.range.first)
                            if (nearPrefix.contains('+')) {
                                surgeFares.add(amount)
                            } else {
                                fares.add(amount)
                            }
                        }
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

        val tarifa = fares.maxOrNull() ?: surgeFares.maxOrNull() ?: return null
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
