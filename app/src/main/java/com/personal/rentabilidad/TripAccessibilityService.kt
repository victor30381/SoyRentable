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

    private lateinit var configManager: ConfigManager
    private var lastTriggerTimeMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        configManager = ConfigManager(this)
        Log.i(TAG, "Servicio de accesibilidad SoyRentable conectado")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            return
        }

        val rootNode = rootInActiveWindow ?: return
        val extractedTexts = mutableListOf<String>()

        try {
            collectVisibleTexts(rootNode, extractedTexts)
        } finally {
            @Suppress("DEPRECATION")
            rootNode.recycle()
        }

        if (extractedTexts.isEmpty()) return

        if (configManager.debugMode) {
            val joined = extractedTexts.joinToString(" | ")
            Log.d(TAG, "Textos extraídos (${event.packageName}): $joined")
            configManager.lastDebugInfo = "[${event.packageName}] $joined"
        }

        val parsedTrip = TripTextParser.parse(extractedTexts) ?: return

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

    // Soporta "$ 4.500", "AR$ 4.500", "ARS 4.500", "$4500,50" y "4.500 ARS" / "4.500,00ARS"
    private val FARE_PREFIX_REGEX = Regex(
        """(?<!\+)(?:AR?S?\s*)?\$\s*([0-9]{1,3}(?:[.,][0-9]{3})*(?:[.,][0-9]{1,2})?|[0-9]+(?:[.,][0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE
    )

    private val FARE_SUFFIX_REGEX = Regex(
        """(?<!\+)\b([0-9]{1,3}(?:[.,][0-9]{3})*(?:[.,][0-9]{1,2})?|[0-9]+(?:[.,][0-9]{1,2})?)\s*ARS\b""",
        RegexOption.IGNORE_CASE
    )

    private val FARE_ARS_PREFIX_REGEX = Regex(
        """(?<!\+)\bARS\s*([0-9]{1,3}(?:[.,][0-9]{3})*(?:[.,][0-9]{1,2})?|[0-9]+(?:[.,][0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE
    )

    private val KM_REGEX = Regex(
        """(\d+(?:[.,]\d+)?)\s*km\b""",
        RegexOption.IGNORE_CASE
    )

    private val METERS_REGEX = Regex(
        """(\d+)\s*m\b(?!in)""",
        RegexOption.IGNORE_CASE
    )

    private val MIN_REGEX = Regex(
        """(?<!-)(\d+(?:[.,]\d+)?)\s*(?:min(?:s|uto(?:s)?)?)\b""",
        RegexOption.IGNORE_CASE
    )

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
                parseDecimalNumber(match.groupValues[1])?.let { mins ->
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
