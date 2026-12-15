package com.personal.rentabilidad

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastTriggerTimeMs: Long = 0L
    private var lastTriggerTripKey: String? = null
    private var lastScanMs: Long = 0L
    private var lastDebugRideLogMs: Long = 0L
    private var lastLoggedRideNodes: Int = -1
    private var isPollingActive: Boolean = false
    private var lastEventType: Int = 0
    private var lastEventPkg: String? = null
    private var pendingRideEvent: RideEventSample? = null
    private var lastSkipReason: String? = null
    private var lastSkipLoggedAt = 0L

    private data class RideEventSample(val pkg: String, val eventType: Int, val texts: List<String>)

    private val trailingScanRunnable = Runnable {
        if (!configManager.detectorEnabled) return@Runnable
        lastScanMs = System.currentTimeMillis()
        val sample = pendingRideEvent
        pendingRideEvent = null
        scanWindows(
            source = "TRAILING_SCAN",
            eventType = sample?.eventType ?: lastEventType,
            eventPkg = sample?.pkg ?: lastEventPkg,
            eventSourceTexts = sample?.texts.orEmpty()
        )
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            isPollingActive = false
            if (!USE_LEGACY_TEXT_DETECTOR || !configManager.detectorEnabled) return
            lastScanMs = System.currentTimeMillis()
            scanWindows(
                source = "POLL_SCAN",
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                eventPkg = lastEventPkg,
                eventSourceTexts = emptyList()
            )
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connectedService = this
        Log.i(TAG, "Servicio de accesibilidad SoyRentable conectado")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!configManager.detectorEnabled) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) {
            return
        }

        val eventPkg = event.packageName?.toString()
        if (eventPkg != null && isIgnoredPackage(eventPkg)) {
            return
        }

        val isRideEventPkg = eventPkg != null && isRideApp(eventPkg)
        if (isRideEventPkg) {
            configManager.uberEventsCount = configManager.uberEventsCount + 1
        }

        if ((eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) && !isRideEventPkg
        ) {
            return
        }

        lastEventType = eventType
        lastEventPkg = eventPkg

        val nowMs = System.currentTimeMillis()
        val deltaMs = nowMs - lastScanMs
        if (deltaMs < DEBOUNCE_DELAY_MS) {
            // Debounce con trailing: reprogramar para escanear al terminar la ráfaga.
            if (isRideEventPkg && eventPkg != null) {
                val texts = collectFromEventSource(event)
                // Guardar una muestra, sin combinar textos de eventos o tarjetas diferentes.
                if (texts.isNotEmpty()) pendingRideEvent = RideEventSample(eventPkg, eventType, texts)
            }
            mainHandler.removeCallbacks(trailingScanRunnable)
            mainHandler.postDelayed(trailingScanRunnable, (DEBOUNCE_DELAY_MS - deltaMs).coerceIn(1L, DEBOUNCE_DELAY_MS))
            return
        }

        mainHandler.removeCallbacks(trailingScanRunnable)
        lastScanMs = nowMs

        val pending = pendingRideEvent
        pendingRideEvent = null
        val sourceTexts = if (isRideEventPkg) collectFromEventSource(event) else emptyList()
        if (sourceTexts.isEmpty() && pending != null && pending.pkg == eventPkg) {
            scanWindows("EVENT", pending.eventType, pending.pkg, pending.texts)
        } else {
            scanWindows("EVENT", eventType, eventPkg, sourceTexts)
        }
    }

    private fun scanWindows(
        source: String,
        eventType: Int,
        eventPkg: String?,
        eventSourceTexts: List<String>
    ) {
        val isRideEventPkg = eventPkg != null && isRideApp(eventPkg)
        if (ImageOfferService.running) return

        // Se leen TODAS las ventanas (la ventana activa puede ser el modal).
        val windowsTexts = collectTextsPerWindow().toMutableList()

        // Respaldo con event.source y event.text si es Uber/DiDi.
        if (isRideEventPkg && eventSourceTexts.isNotEmpty()) {
            windowsTexts.add(
                WindowTexts(
                    pkg = eventPkg.orEmpty(),
                    texts = eventSourceTexts,
                    info = "pkg=${eventPkg ?: "null"} (event.source) textos=${eventSourceTexts.size}",
                    isActive = true,
                    isFocused = true
                )
            )
        }
        val rideWindowsAll = windowsTexts.filter { isRideApp(it.pkg) }
        val totalRideTextNodes = rideWindowsAll.sumOf { it.texts.size }

        // Polling cada 400 ms mientras haya ventana de Uber/DiDi visible.
        updatePolling(rideWindowsAll.isNotEmpty())

        if (isRideEventPkg || rideWindowsAll.isNotEmpty()) {
            val shouldLog = source != "POLL_SCAN" ||
                totalRideTextNodes > 0 ||
                totalRideTextNodes != lastLoggedRideNodes
            if (shouldLog) {
                lastLoggedRideNodes = totalRideTextNodes
                appendDiagLog(
                    "${nowTimestampMs()} | $source | ${eventTypeName(eventType)} | " +
                        "pkg=${eventPkg ?: "null"} | ventanasRide=${rideWindowsAll.size} | nodosTexto=$totalRideTextNodes"
                )
            }
        }

        for (rw in rideWindowsAll) {
            if (configManager.debugMode && containsAcceptKeyword(rw.texts)) {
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
        if (totalRideTextNodes == 0) {
            if (isRideEventPkg && source != "POLL_SCAN") noteDetectionState("UBER_DIDI_SIN_TEXTO")
            return
        }

        val allTexts = rideWindowsAll.flatMap { it.texts }

        if (configManager.debugMode) {
            val joined = allTexts.joinToString(" | ")
            Log.d(TAG, "Textos extraídos (${eventPkg ?: "null"}): $joined")
            // Solo pisar la última captura si el evento involucra a Uber/DiDi.
            if (windowsTexts.any { isRideApp(it.pkg) }) {
                configManager.lastDebugInfo = "[${eventPkg ?: "null"}] $joined"
            }
        }

        var parsedTrip: ParsedTripData? = null
        var offerDebug: String? = null

        for (windowText in windowsTexts) {
            if (isIgnoredPackage(windowText.pkg)) continue
            if (!isRideApp(windowText.pkg)) continue

            val textsToParse = windowText.modalTexts.ifEmpty { windowText.texts }
            val hasDistance = textsToParse.any { TripTextParser.containsDistance(it) }
            val trip = OfferCardDetector.detect(
                windowText.texts, windowText.modalTexts, windowText.pkg == UBER_PACKAGE
            )

            val joined = textsToParse.joinToString(" | ")

            if (offerDebug == null && hasDistance &&
                (trip != null || windowText.modalTexts.isNotEmpty() || OfferCardDetector.hasOfferHint(windowText.texts))
            ) {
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
            if (rideWindowsAll.any { it.modalTexts.isNotEmpty() || OfferCardDetector.hasOfferHint(it.texts) }) {
                noteDetectionState("OFERTA_VISIBLE_DATOS_INSUFICIENTES")
            }
            return
        }

        lastSkipReason = null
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
            putExtra(OverlayService.EXTRA_AUTO_DETECTED, true)
            putExtra(OverlayService.EXTRA_TARIFA, result.tarifa)
            putExtra(OverlayService.EXTRA_KM_TOTALES, result.kmTotales)
            putExtra(OverlayService.EXTRA_MINUTOS_TOTALES, result.minutosTotales)
            putExtra(OverlayService.EXTRA_PESOS_KM, result.pesosPorKm)
            putExtra(OverlayService.EXTRA_PESOS_HORA, result.pesosPorHora)
            putExtra(OverlayService.EXTRA_STATUS, result.status.name)
            putExtra(OverlayService.EXTRA_KM_RECOGIDA, result.kmRecogida ?: -1f)
            putExtra(OverlayService.EXTRA_EXCEDE_RECOGIDA, result.excedeMaxRecogida)
            putExtra(OverlayService.EXTRA_TIENE_TIEMPO, result.tieneTiempo)
        }

        try {
            ContextCompat.startForegroundService(this, intent)
            val msg = "${nowTimestampMs()} | OFERTA_LEIDA_OVERLAY_SOLICITADO"
            configManager.lastPipelineStatus = msg
            appendDiagLog(msg)
        } catch (t: Throwable) {
            val msg = "${nowTimestampMs()} | OVERLAY_ERROR ${t.javaClass.simpleName}: ${t.message}"
            configManager.lastPipelineStatus = msg
            appendDiagLog(msg)
            Log.e(TAG, "Error al iniciar OverlayService", t)
        }
    }

    private fun noteDetectionState(reason: String) {
        val now = System.currentTimeMillis()
        if (reason == lastSkipReason && now - lastSkipLoggedAt < 2_000L) return
        lastSkipReason = reason
        lastSkipLoggedAt = now
        val msg = "${nowTimestampMs()} | $reason"
        configManager.lastPipelineStatus = msg
        appendDiagLog(msg)
    }

    override fun onInterrupt() {
        Log.w(TAG, "Servicio de accesibilidad interrumpido")
        stopTimers()
    }

    override fun onDestroy() {
        stopTimers()
        if (connectedService === this) connectedService = null
        stopService(Intent(this, ImageOfferService::class.java))
        super.onDestroy()
    }

    private fun stopTimers() {
        mainHandler.removeCallbacks(trailingScanRunnable)
        mainHandler.removeCallbacks(pollRunnable)
        pendingRideEvent = null
        isPollingActive = false
    }

    private fun updatePolling(hasRideWindow: Boolean) {
        if (hasRideWindow) {
            if (!isPollingActive) {
                isPollingActive = true
                mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
            }
        } else if (isPollingActive) {
            mainHandler.removeCallbacks(pollRunnable)
            isPollingActive = false
        }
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
        val nodes: List<NodeDebugInfo> = emptyList(),
        val modalTexts: List<String> = emptyList()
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
                    if (!isRideApp(pkg)) continue
                    root.refresh()

                    val texts = mutableListOf<String>()
                    val nodes = if (configManager.debugMode) mutableListOf<NodeDebugInfo>() else null
                    collectAllTexts(root, texts, nodes)
                    val modalTexts = if (texts.isNotEmpty()) {
                        extractAnchoredModalTexts(root)
                    } else {
                        emptyList()
                    }

                    val info = buildString {
                        append("pkg=$pkg")
                        append(" active=${window.isActive}")
                        append(" focused=${window.isFocused}")
                        append(" tipo=${window.type}")
                        window.title?.toString()?.takeIf { it.isNotBlank() }?.let {
                            append(" titulo=$it")
                        }
                        append(" textos=${texts.size}")
                        if (modalTexts.isNotEmpty()) append(" modalTextos=${modalTexts.size}")
                    }
                    result.add(
                        WindowTexts(pkg, texts, info, window.isActive, window.isFocused, nodes.orEmpty(), modalTexts)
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
        if (result.none { it.texts.isNotEmpty() }) {
            val root = rootInActiveWindow
            if (root != null) {
                try {
                    root.refresh()
                    val pkg = root.packageName?.toString().orEmpty()
                    if (isRideApp(pkg)) {
                        val texts = mutableListOf<String>()
                        val nodes = if (configManager.debugMode) mutableListOf<NodeDebugInfo>() else null
                        collectAllTexts(root, texts, nodes)
                        val modalTexts = if (texts.isNotEmpty()) {
                            extractAnchoredModalTexts(root)
                        } else {
                            emptyList()
                        }
                        if (texts.isNotEmpty()) {
                            result.add(
                                WindowTexts(
                                    pkg,
                                    texts,
                                    "pkg=$pkg (ventana activa de respaldo) textos=${texts.size}",
                                    true,
                                    true,
                                    nodes.orEmpty(),
                                    modalTexts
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
        event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it !in out }
            ?.let { out.add(it) }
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

    private fun isIgnoredPackage(pkg: String): Boolean {
        if (pkg == packageName) return true
        if (pkg == "com.android.intentresolver" ||
            pkg == "com.android.systemui" ||
            pkg == "com.android.chrome" ||
            pkg == "com.whatsapp"
        ) {
            return true
        }
        return pkg.contains("launcher", ignoreCase = true)
    }

    /**
     * Busca el nodo del botón "Aceptar"/"Seleccionar"/"Accept" y sube por sus
     * ancestros hasta encontrar el contenedor del modal que ya incluye tarifa y distancia.
     */
    private fun extractAnchoredModalTexts(root: AccessibilityNodeInfo): List<String> {
        val anchor = findAcceptAnchorNode(root) ?: return emptyList()
        var current: AccessibilityNodeInfo? = anchor
        var bestFallback: List<String> = emptyList()
        var depth = 0

        while (current != null && depth < 12) {
            val texts = mutableListOf<String>()
            collectAllTexts(current, texts)
            if (texts.size <= MAX_MODAL_TEXTS) {
                if (TripTextParser.parse(texts) != null) {
                    if (current !== root) {
                        @Suppress("DEPRECATION")
                        current.recycle()
                    }
                    return texts
                }
                if (texts.any { TripTextParser.containsDistance(it) }) {
                    bestFallback = texts
                }
            } else {
                if (current !== root) {
                    @Suppress("DEPRECATION")
                    current.recycle()
                }
                break
            }

            val node = current
            val parent = runCatching { node.parent }.getOrNull()
            if (current !== root) {
                @Suppress("DEPRECATION")
                current.recycle()
            }
            if (parent == null || parent == root) {
                if (parent != null && parent !== root) {
                    @Suppress("DEPRECATION")
                    parent.recycle()
                }
                break
            }
            current = parent
            depth++
        }

        return bestFallback
    }

    private fun findAcceptAnchorNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val matchesOwn = (text.isNotEmpty() && isAcceptActionText(text)) ||
            (desc.isNotEmpty() && isAcceptActionText(desc))

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findAcceptAnchorNode(child)
            if (found != null) {
                if (found !== child) {
                    @Suppress("DEPRECATION")
                    child.recycle()
                }
                return found
            }
            @Suppress("DEPRECATION")
            child.recycle()
        }

        return if (matchesOwn) AccessibilityNodeInfo.obtain(node) else null
    }

    private fun isAcceptActionText(value: String): Boolean = OfferCardDetector.isAcceptActionText(value)

    private fun containsAcceptKeyword(texts: List<String>): Boolean = texts.any(::isAcceptActionText)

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
        private var connectedService: TripAccessibilityService? = null
        internal fun uberInForeground(): Boolean =
            runCatching {
                val service = connectedService ?: return@runCatching false
                val applications = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                val focused = applications.filter { it.isFocused }
                if (focused.size > 1) return@runCatching false
                val focusedPackage = focused.singleOrNull()?.root?.packageName?.toString()
                val activePackage = service.rootInActiveWindow?.packageName?.toString()
                (focusedPackage ?: activePackage) == UBER_PACKAGE
            }.getOrDefault(false)

        private const val USE_LEGACY_TEXT_DETECTOR = false
        private const val TAG = "SoyRentableA11y"
        private const val COOLDOWN_MS = 4000L
        private const val DEBOUNCE_DELAY_MS = 120L
        private const val POLL_INTERVAL_MS = 400L
        private const val DEBUG_RIDE_LOG_INTERVAL_MS = 1000L
        private const val MAX_TEXTS_PER_WINDOW = 800
        private const val MAX_MODAL_TEXTS = 80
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
        val minutesList = mutableListOf<Float>()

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
                        minutesList.add(mins)
                    }
                }
            }
        }

        val tarifa = fares.maxOrNull() ?: surgeFares.maxOrNull() ?: return null
        val uniqueDistances = distancesKm.distinct()
        val totalKm = uniqueDistances.sum()
        if (uniqueDistances.isEmpty() || totalKm <= 0f) return null

        val uniqueMinutes = minutesList.distinct()
        val totalMin = uniqueMinutes.sum()
        val tieneTiempo = uniqueMinutes.isNotEmpty() && totalMin > 0f

        // Si hay 2 o más distancias, la primera corresponde al trayecto hasta el pasajero
        val kmRecogida = if (uniqueDistances.size >= 2) uniqueDistances.first() else null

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
