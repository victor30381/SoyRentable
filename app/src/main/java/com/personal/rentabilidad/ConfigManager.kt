package com.personal.rentabilidad

import android.content.Context
import android.content.SharedPreferences

/**
 * Gestor de configuración persistente en SharedPreferences para los parámetros de rentabilidad.
 */
class ConfigManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var minPesosKm: Float
        get() = prefs.getFloat(KEY_MIN_PESOS_KM, DEFAULT_MIN_PESOS_KM)
        set(value) = prefs.edit().putFloat(KEY_MIN_PESOS_KM, value).apply()

    var minPesosHora: Float
        get() = prefs.getFloat(KEY_MIN_PESOS_HORA, DEFAULT_MIN_PESOS_HORA)
        set(value) = prefs.edit().putFloat(KEY_MIN_PESOS_HORA, value).apply()

    var duracionOverlaySeg: Int
        get() = prefs.getInt(KEY_DURACION_OVERLAY_SEG, DEFAULT_DURACION_OVERLAY_SEG)
        set(value) = prefs.edit().putInt(KEY_DURACION_OVERLAY_SEG, value).apply()

    var maxKmRecogida: Float
        get() = prefs.getFloat(KEY_MAX_KM_RECOGIDA, DEFAULT_MAX_KM_RECOGIDA)
        set(value) = prefs.edit().putFloat(KEY_MAX_KM_RECOGIDA, value).apply()

    var debugMode: Boolean
        get() = prefs.getBoolean(KEY_DEBUG_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_DEBUG_MODE, value).apply()

    /**
     * Interruptor general de la app. Si está en false el servicio de
     * accesibilidad sigue conectado, pero ignora las ofertas.
     */
    var detectorEnabled: Boolean
        get() = prefs.getBoolean(KEY_DETECTOR_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_DETECTOR_ENABLED, value).apply()

    var lastDebugInfo: String
        get() = prefs.getString(KEY_LAST_DEBUG_INFO, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_DEBUG_INFO, value).apply()

    /**
     * Última captura que contenía una distancia (km/m). Sirve para conservar
     * el texto de la tarjeta de oferta aunque después Uber/DiDi vuelva a su
     * pantalla de inicio y sobrescriba [lastDebugInfo].
     */
    var lastOfferDebugInfo: String
        get() = prefs.getString(KEY_LAST_OFFER_DEBUG_INFO, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_OFFER_DEBUG_INFO, value).apply()

    /**
     * Historial de las últimas capturas que tenían distancia, para no perder
     * la lectura de la ventana emergente cuando vuelve la pantalla principal.
     */
    var lastOfferHistory: String
        get() = prefs.getString(KEY_LAST_OFFER_HISTORY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_OFFER_HISTORY, value).apply()

    /** Detalle de todas las ventanas vistas en el último evento (para depuración). */
    var lastWindowsDebugInfo: String
        get() = prefs.getString(KEY_LAST_WINDOWS_DEBUG_INFO, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_WINDOWS_DEBUG_INFO, value).apply()

    /** Historial de eventos y ventanas, para conservar el modal aunque se cierre. */
    var lastEventHistory: String
        get() = prefs.getString(KEY_LAST_EVENT_HISTORY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_EVENT_HISTORY, value).apply()

    /** Cantidad total de eventos recibidos de Uber/DiDi. */
    var uberEventsCount: Int
        get() = prefs.getInt(KEY_UBER_EVENTS_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_UBER_EVENTS_COUNT, value).apply()

    /** Cantidad de ventanas de Uber/DiDi que contenían "Aceptar"/"Seleccionar"/"Accept". */
    var acceptWindowsCount: Int
        get() = prefs.getInt(KEY_ACCEPT_WINDOWS_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_ACCEPT_WINDOWS_COUNT, value).apply()

    /** Snapshots de nodos (clase y bounds) solo de ventanas de Uber/DiDi con "Aceptar". */
    var acceptSnapshots: String
        get() = prefs.getString(KEY_ACCEPT_SNAPSHOTS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ACCEPT_SNAPSHOTS, value).apply()

    /** Último estado o error registrado en las etapas del pipeline. */
    var lastPipelineStatus: String
        get() = prefs.getString(KEY_LAST_PIPELINE_STATUS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_PIPELINE_STATUS, value).apply()

    var ocrSessionReport: String
        get() = prefs.getString("ocr_session_report", "").orEmpty()
        set(value) = prefs.edit().putString("ocr_session_report", value).apply()

    var ocrOverlayResult: String
        get() = prefs.getString("ocr_overlay_result", "").orEmpty()
        set(value) = prefs.edit().putString("ocr_overlay_result", value).apply()

    fun resetDiagnostics() {
        prefs.edit()
            .remove("ocr_session_report")
            .remove("ocr_overlay_result")
            .putInt(KEY_UBER_EVENTS_COUNT, 0)
            .putInt(KEY_ACCEPT_WINDOWS_COUNT, 0)
            .putString(KEY_ACCEPT_SNAPSHOTS, "")
            .putString(KEY_LAST_PIPELINE_STATUS, "")
            .putString(KEY_LAST_DEBUG_INFO, "")
            .putString(KEY_LAST_OFFER_DEBUG_INFO, "")
            .putString(KEY_LAST_OFFER_HISTORY, "")
            .putString(KEY_LAST_WINDOWS_DEBUG_INFO, "")
            .putString(KEY_LAST_EVENT_HISTORY, "")
            .apply()
    }

    fun saveAll(
        minPesosKm: Float,
        minPesosHora: Float,
        duracionOverlaySeg: Int,
        maxKmRecogida: Float = this.maxKmRecogida,
        debugMode: Boolean = this.debugMode
    ) {
        prefs.edit()
            .putFloat(KEY_MIN_PESOS_KM, minPesosKm)
            .putFloat(KEY_MIN_PESOS_HORA, minPesosHora)
            .putInt(KEY_DURACION_OVERLAY_SEG, duracionOverlaySeg)
            .putFloat(KEY_MAX_KM_RECOGIDA, maxKmRecogida)
            .putBoolean(KEY_DEBUG_MODE, debugMode)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "soy_rentable_prefs"

        const val KEY_MIN_PESOS_KM = "min_pesos_km"
        const val KEY_MIN_PESOS_HORA = "min_pesos_hora"
        const val KEY_DURACION_OVERLAY_SEG = "duracion_overlay_seg"
        const val KEY_MAX_KM_RECOGIDA = "max_km_recogida"
        const val KEY_DEBUG_MODE = "debug_mode"
        const val KEY_DETECTOR_ENABLED = "detector_enabled"
        const val KEY_LAST_DEBUG_INFO = "last_debug_info"
        const val KEY_LAST_OFFER_DEBUG_INFO = "last_offer_debug_info"
        const val KEY_LAST_OFFER_HISTORY = "last_offer_history"
        const val KEY_LAST_WINDOWS_DEBUG_INFO = "last_windows_debug_info"
        const val KEY_LAST_EVENT_HISTORY = "last_event_history"
        const val KEY_UBER_EVENTS_COUNT = "uber_events_count"
        const val KEY_ACCEPT_WINDOWS_COUNT = "accept_windows_count"
        const val KEY_ACCEPT_SNAPSHOTS = "accept_snapshots"
        const val KEY_LAST_PIPELINE_STATUS = "last_pipeline_status"

        const val DEFAULT_MIN_PESOS_KM = 800f
        const val DEFAULT_MIN_PESOS_HORA = 12000f
        const val DEFAULT_DURACION_OVERLAY_SEG = 6
        const val DEFAULT_MAX_KM_RECOGIDA = 3.0f
    }
}
