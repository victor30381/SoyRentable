package com.personal.rentabilidad

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat

class MainActivity : AppCompatActivity() {

    private lateinit var configManager: ConfigManager

    private lateinit var etMinPesosKm: EditText
    private lateinit var etMinPesosHora: EditText
    private lateinit var etCostoKm: EditText
    private lateinit var etMaxKmRecogida: EditText
    private lateinit var etDuracionOverlay: EditText
    private lateinit var cbDebugMode: CheckBox

    private lateinit var tvEstadoOverlay: TextView
    private lateinit var tvEstadoAccesibilidad: TextView
    private lateinit var tvDebugOutput: TextView
    private lateinit var btnCompartirDebug: Button

    private lateinit var btnToggleServicio: ImageButton
    private lateinit var tvServicioEstado: TextView
    private lateinit var tvServicioDetalle: TextView
    private lateinit var tvContadoresDiag: TextView
    private lateinit var tvEstadoPipeline: TextView
    private lateinit var btnCompartirDiag: Button
    private lateinit var btnLimpiarDiag: Button
    private lateinit var tvVersion: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        configManager = ConfigManager(this)

        etMinPesosKm = findViewById(R.id.etMinPesosKm)
        etMinPesosHora = findViewById(R.id.etMinPesosHora)
        etCostoKm = findViewById(R.id.etCostoKm)
        etMaxKmRecogida = findViewById(R.id.etMaxKmRecogida)
        etDuracionOverlay = findViewById(R.id.etDuracionOverlay)
        cbDebugMode = findViewById(R.id.cbDebugMode)

        tvEstadoOverlay = findViewById(R.id.tvEstadoOverlay)
        tvEstadoAccesibilidad = findViewById(R.id.tvEstadoAccesibilidad)
        tvDebugOutput = findViewById(R.id.tvDebugOutput)
        btnCompartirDebug = findViewById(R.id.btnCompartirDebug)

        btnToggleServicio = findViewById(R.id.btnToggleServicio)
        tvServicioEstado = findViewById(R.id.tvServicioEstado)
        tvServicioDetalle = findViewById(R.id.tvServicioDetalle)
        tvContadoresDiag = findViewById(R.id.tvContadoresDiag)
        tvEstadoPipeline = findViewById(R.id.tvEstadoPipeline)
        btnCompartirDiag = findViewById(R.id.btnCompartirDiag)
        btnLimpiarDiag = findViewById(R.id.btnLimpiarDiag)
        tvVersion = findViewById(R.id.tvVersion)

        updateVersionLabel()

        loadConfigToUi()

        findViewById<Button>(R.id.btnGuardar).setOnClickListener {
            saveConfigFromUi()
        }

        findViewById<Button>(R.id.btnPermisoOverlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnPermisoAccesibilidad).setOnClickListener {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnProbarOverlay).setOnClickListener {
            testOverlayCard()
        }

        btnCompartirDebug.setOnClickListener {
            shareDebugInfo()
        }

        btnCompartirDiag.setOnClickListener {
            shareFullDiagLog()
        }

        btnLimpiarDiag.setOnClickListener {
            configManager.resetDiagnostics()
            TripAccessibilityService.clearDiagLog(this)
            updateDiagCounters()
            updateDebugPanel()
            Toast.makeText(this, "Contadores y log reiniciados", Toast.LENGTH_SHORT).show()
        }

        btnToggleServicio.setOnClickListener {
            toggleDetector()
        }

        cbDebugMode.setOnCheckedChangeListener { _, isChecked ->
            configManager.debugMode = isChecked
            updateDebugPanel()
        }

        requestNotificationPermissionIfNeeded()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionIndicators()
        refreshToggleState()
        updateDiagCounters()
        updateDebugPanel()
    }

    private fun loadConfigToUi() {
        etMinPesosKm.setText(formatNumberInput(configManager.minPesosKm))
        etMinPesosHora.setText(formatNumberInput(configManager.minPesosHora))
        etCostoKm.setText(formatNumberInput(configManager.costoKm))
        etMaxKmRecogida.setText(formatNumberInput(configManager.maxKmRecogida))
        etDuracionOverlay.setText(configManager.duracionOverlaySeg.toString())
        cbDebugMode.isChecked = configManager.debugMode
    }

    private fun saveConfigFromUi(): Boolean {
        val minKm = etMinPesosKm.text.toString().replace(",", ".").toFloatOrNull()
        val minHora = etMinPesosHora.text.toString().replace(",", ".").toFloatOrNull()
        val costoKm = etCostoKm.text.toString().replace(",", ".").toFloatOrNull()
        val maxKmRecogida = etMaxKmRecogida.text.toString().replace(",", ".").toFloatOrNull()
        val duracion = etDuracionOverlay.text.toString().toIntOrNull()

        if (minKm == null || minKm <= 0f ||
            minHora == null || minHora <= 0f ||
            costoKm == null || costoKm < 0f ||
            maxKmRecogida == null || maxKmRecogida < 0f ||
            duracion == null || duracion <= 0
        ) {
            Toast.makeText(
                this,
                "Por favor ingresa valores numéricos válidos.",
                Toast.LENGTH_SHORT
            ).show()
            return false
        }

        configManager.saveAll(
            minPesosKm = minKm,
            minPesosHora = minHora,
            costoKm = costoKm,
            duracionOverlaySeg = duracion,
            maxKmRecogida = maxKmRecogida,
            debugMode = cbDebugMode.isChecked
        )

        updateDebugPanel()
        Toast.makeText(this, "Configuración guardada", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun updatePermissionIndicators() {
        val overlayEnabled = Settings.canDrawOverlays(this)
        if (overlayEnabled) {
            tvEstadoOverlay.text = "ACTIVO"
            tvEstadoOverlay.setTextColor(Color.parseColor("#1B5E20"))
            tvEstadoOverlay.setBackgroundResource(R.drawable.bg_badge_active)
        } else {
            tvEstadoOverlay.text = "INACTIVO"
            tvEstadoOverlay.setTextColor(Color.parseColor("#C62828"))
            tvEstadoOverlay.setBackgroundResource(R.drawable.bg_badge_inactive)
        }

        val a11yEnabled = isAccessibilityServiceEnabled()
        if (a11yEnabled) {
            tvEstadoAccesibilidad.text = "ACTIVO"
            tvEstadoAccesibilidad.setTextColor(Color.parseColor("#1B5E20"))
            tvEstadoAccesibilidad.setBackgroundResource(R.drawable.bg_badge_active)
        } else {
            tvEstadoAccesibilidad.text = "INACTIVO"
            tvEstadoAccesibilidad.setTextColor(Color.parseColor("#C62828"))
            tvEstadoAccesibilidad.setBackgroundResource(R.drawable.bg_badge_inactive)
        }
    }

    /**
     * Pinta el botón general: verde si realmente puede detectar ofertas
     * (interruptor + accesibilidad + superposición) y rojo si no.
     */
    private fun refreshToggleState() {
        val a11yEnabled = isAccessibilityServiceEnabled()
        val overlayEnabled = Settings.canDrawOverlays(this)
        val active = configManager.detectorEnabled && a11yEnabled && overlayEnabled

        if (active) {
            btnToggleServicio.setBackgroundResource(R.drawable.bg_play_toggle_active)
            btnToggleServicio.setImageResource(android.R.drawable.ic_media_play)
            btnToggleServicio.setColorFilter(Color.WHITE)
            tvServicioEstado.text = "SoyRentable ACTIVO"
            tvServicioEstado.setTextColor(Color.parseColor("#1B5E20"))
            tvServicioDetalle.text = "Detectando ofertas. Toca para pausar."
        } else {
            btnToggleServicio.setBackgroundResource(R.drawable.bg_play_toggle_inactive)
            btnToggleServicio.setImageResource(R.drawable.ic_cruz_blanca)
            btnToggleServicio.setColorFilter(Color.WHITE)
            tvServicioEstado.text = "SoyRentable PAUSADO"
            tvServicioEstado.setTextColor(Color.parseColor("#C62828"))
            tvServicioDetalle.text = when {
                !configManager.detectorEnabled -> "Toca para activar."
                !a11yEnabled -> "Falta activar Lectura de pantalla."
                else -> "Falta el permiso de Ventana Flotante."
            }
        }
    }

    private fun toggleDetector() {
        val a11yEnabled = isAccessibilityServiceEnabled()
        val overlayEnabled = Settings.canDrawOverlays(this)

        // Si estaba realmente activo, se pausa.
        if (configManager.detectorEnabled && a11yEnabled && overlayEnabled) {
            configManager.detectorEnabled = false
            Toast.makeText(this, "SoyRentable pausado", Toast.LENGTH_SHORT).show()
            refreshToggleState()
            return
        }

        // Si estaba pausado (o faltaba un permiso), se intenta activar.
        configManager.detectorEnabled = true

        if (!a11yEnabled) {
            Toast.makeText(
                this,
                "Activá SoyRentable en Accesibilidad para empezar",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else if (!overlayEnabled) {
            Toast.makeText(
                this,
                "Activá la Ventana Flotante para ver el semáforo",
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } else {
            Toast.makeText(this, "SoyRentable activo", Toast.LENGTH_SHORT).show()
        }

        refreshToggleState()
    }

    private fun updateVersionLabel() {
        runCatching {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = PackageInfoCompat.getLongVersionCode(info)
            tvVersion.text = "Versión ${info.versionName} (build $code)"
        }
    }

    private fun updateDiagCounters() {
        val uberCount = configManager.uberEventsCount
        val acceptCount = configManager.acceptWindowsCount
        tvContadoresDiag.text =
            "Eventos de Uber/DiDi recibidos: $uberCount\nVentanas con 'Aceptar': $acceptCount"
        val pipeline = configManager.lastPipelineStatus
        tvEstadoPipeline.text = if (pipeline.isBlank()) {
            "Último estado: sin datos"
        } else {
            "Último estado: $pipeline"
        }
    }

    private fun shareFullDiagLog() {
        val logTail = TripAccessibilityService.readDiagLog(this, maxChars = 8000)
        val snapshots = configManager.acceptSnapshots
        val report = buildString {
            append("=== SoyRentable Diagnóstico ===\n")
            append("Eventos Uber/DiDi recibidos: ${configManager.uberEventsCount}\n")
            append("Ventanas con 'Aceptar': ${configManager.acceptWindowsCount}\n")
            append("Último estado: ${configManager.lastPipelineStatus.ifBlank { "sin datos" }}\n\n")
            append("=== Snapshots con 'Aceptar' (clase y bounds) ===\n")
            append(snapshots.ifBlank { "(ninguno capturado aún)" })
            append("\n\n=== Log de eventos Uber/DiDi ===\n")
            append(logTail.ifBlank { "(log vacío)" })
        }

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "SoyRentable - diagnóstico de eventos")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        startActivity(Intent.createChooser(sendIntent, "Compartir log de diagnóstico"))
    }

    private fun updateDebugPanel() {
        if (configManager.debugMode) {
            val info = configManager.lastDebugInfo
            val offerInfo = configManager.lastOfferDebugInfo
            val offerHistory = configManager.lastOfferHistory
            val acceptSnapshots = configManager.acceptSnapshots

            val text = buildString {
                if (acceptSnapshots.isNotBlank()) {
                    append("Snapshots de ventanas con 'Aceptar' (clase y bounds):\n")
                    append(acceptSnapshots.take(2500))
                    append("\n\n")
                }
                append("Última captura:\n")
                append(
                    if (info.isBlank()) {
                        "Aún no se han capturado textos de Uber/DiDi."
                    } else {
                        info.take(500)
                    }
                )
                if (offerHistory.isNotBlank()) {
                    append("\n\nHistorial de capturas con distancia (últimas 5):\n")
                    append(offerHistory.take(1200))
                } else if (offerInfo.isNotBlank()) {
                    append("\n\nÚltima captura con distancia (oferta):\n")
                    append(offerInfo.take(500))
                }

                val eventHistory = configManager.lastEventHistory
                if (eventHistory.isNotBlank()) {
                    append("\n\nHistorial de eventos y ventanas (últimos 10):\n")
                    append(eventHistory.take(1800))
                }

                val windowsInfo = configManager.lastWindowsDebugInfo
                if (windowsInfo.isNotBlank()) {
                    append("\n\nVentanas detectadas:\n")
                    append(windowsInfo.take(500))
                }
            }

            tvDebugOutput.text = text
            tvDebugOutput.visibility = View.VISIBLE
            btnCompartirDebug.visibility = View.VISIBLE
        } else {
            tvDebugOutput.visibility = View.GONE
            btnCompartirDebug.visibility = View.GONE
        }
    }

    private fun shareDebugInfo() {
        val text = tvDebugOutput.text.toString()
        if (text.isBlank()) return

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "SoyRentable - captura de depuración")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(sendIntent, "Compartir captura"))
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val expectedFull = "$packageName/${TripAccessibilityService::class.java.name}"
        val expectedShort = "$packageName/.${TripAccessibilityService::class.java.simpleName}"

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val service = splitter.next()
            if (service.equals(expectedFull, ignoreCase = true) ||
                service.equals(expectedShort, ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    private fun testOverlayCard() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Activa primero el permiso de Superposición sobre apps.",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        saveConfigFromUi()

        // Simulación de un viaje de $4.850, 5.2 km totales (1.2 km recogida) y 16 min totales
        val simulatedResult = ProfitCalculator.calculate(
            tarifa = 4850f,
            kmTotales = 5.2f,
            minutosTotales = 16f,
            config = configManager,
            kmRecogida = 1.2f
        )

        val intent = Intent(this, OverlayService::class.java).apply {
            putExtra(OverlayService.EXTRA_TARIFA, simulatedResult.tarifa)
            putExtra(OverlayService.EXTRA_KM_TOTALES, simulatedResult.kmTotales)
            putExtra(OverlayService.EXTRA_MINUTOS_TOTALES, simulatedResult.minutosTotales)
            putExtra(OverlayService.EXTRA_GANANCIA_NETA, simulatedResult.gananciaNeta)
            putExtra(OverlayService.EXTRA_PESOS_KM, simulatedResult.pesosPorKmNeto)
            putExtra(OverlayService.EXTRA_PESOS_HORA, simulatedResult.pesosPorHoraNeto)
            putExtra(OverlayService.EXTRA_STATUS, simulatedResult.status.name)
            putExtra(OverlayService.EXTRA_KM_RECOGIDA, simulatedResult.kmRecogida ?: -1f)
            putExtra(OverlayService.EXTRA_EXCEDE_RECOGIDA, simulatedResult.excedeMaxRecogida)
            putExtra(OverlayService.EXTRA_TIENE_TIEMPO, simulatedResult.tieneTiempo)
        }

        ContextCompat.startForegroundService(this, intent)
    }

    private fun formatNumberInput(value: Float): String {
        return if (value % 1f == 0f) {
            value.toInt().toString()
        } else {
            value.toString()
        }
    }
}
