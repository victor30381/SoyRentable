package com.personal.rentabilidad

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var config: ConfigManager
    private lateinit var minimumKm: EditText
    private lateinit var minimumHour: EditText
    private lateinit var maximumPickup: EditText
    private lateinit var overlaySeconds: EditText
    private lateinit var play: ImageButton
    private lateinit var scanLabel: TextView
    private lateinit var scanHint: TextView
    private lateinit var moreToggle: Button
    private lateinit var morePanel: View
    private lateinit var permissionSummary: TextView
    private lateinit var diagnostics: TextView
    private lateinit var share: Button
    private val main = Handler(Looper.getMainLooper())
    private var pending = false
    private var registered = false

    private val pendingTimeout = Runnable {
        pending = false
        updateState()
    }

    private val scannerUpdates = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ImageOfferService.ACTION_STATE_CHANGED) return
            pending = false
            main.removeCallbacks(pendingTimeout)
            updateState()
        }
    }

    private val screenConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) {
            pending = false
            updateState()
            return@registerForActivityResult
        }
        if (!Settings.canDrawOverlays(this) || !accessibilityEnabled()) {
            pending = false
            revealPermissions()
            return@registerForActivityResult
        }
        pending = true
        updateState()
        try {
            ContextCompat.startForegroundService(this, Intent(this, ImageOfferService::class.java)
                .setAction(ImageOfferService.ACTION_START)
                .putExtra(ImageOfferService.EXTRA_DATA, data)
                .putExtra(ImageOfferService.EXTRA_RESULT, result.resultCode))
            main.removeCallbacks(pendingTimeout)
            main.postDelayed(pendingTimeout, 7000)
        } catch (_: RuntimeException) {
            pending = false
            updateState()
            notify("Android no pudo iniciar la captura.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        config = ConfigManager(this)
        minimumKm = findViewById(R.id.etMinPesosKm)
        minimumHour = findViewById(R.id.etMinPesosHora)
        maximumPickup = findViewById(R.id.etMaxKmRecogida)
        overlaySeconds = findViewById(R.id.etDuracionOverlay)
        play = findViewById(R.id.btnToggleServicio)
        scanLabel = findViewById(R.id.tvServicioEstado)
        scanHint = findViewById(R.id.tvServicioDetalle)
        moreToggle = findViewById(R.id.btnMasOpciones)
        morePanel = findViewById(R.id.panelMasOpciones)
        permissionSummary = findViewById(R.id.tvPermisosResumen)
        diagnostics = findViewById(R.id.tvEstadoPipeline)
        share = findViewById(R.id.btnCompartirDiag)

        minimumKm.setText(number(config.minPesosKm))
        minimumHour.setText(number(config.minPesosHora))
        maximumPickup.setText(number(config.maxKmRecogida))
        overlaySeconds.setText(config.duracionOverlaySeg.coerceIn(1, 60).toString())
        findViewById<Button>(R.id.btnGuardar).setOnClickListener { saveConfig(showToast = true) }
        play.setOnClickListener { toggleScanner() }

        moreToggle.setOnClickListener { setMoreVisible(morePanel.visibility != View.VISIBLE) }
        setMoreVisible(savedInstanceState?.getBoolean("more_visible") == true)
        findViewById<Button>(R.id.btnPermisoOverlay).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        findViewById<Button>(R.id.btnPermisoAccesibilidad).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        share.setOnClickListener {
            val report = config.ocrSessionReport
            if (report.isBlank()) return@setOnClickListener
            val payload = "=== SoyRentable Diagnóstico ===\n$report\nVentana: " +
                config.ocrOverlayResult.ifBlank { "sin confirmación" }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, payload)
            }
            startActivity(Intent.createChooser(intent, "Compartir diagnóstico"))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("more_visible", morePanel.visibility == View.VISIBLE)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, scannerUpdates, IntentFilter(ImageOfferService.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
    }

    override fun onResume() { super.onResume(); updateState() }

    override fun onStop() {
        if (registered) {
            unregisterReceiver(scannerUpdates)
            registered = false
        }
        super.onStop()
    }

    override fun onDestroy() { main.removeCallbacks(pendingTimeout); super.onDestroy() }

    private fun updateState() {
        val running = ImageOfferService.running
        val overlay = Settings.canDrawOverlays(this)
        val accessibility = accessibilityEnabled()
        play.isEnabled = !pending
        play.alpha = if (pending) .6f else 1f
        play.setBackgroundResource(if (running) R.drawable.bg_play_toggle_inactive else R.drawable.bg_play_toggle_active)
        play.setImageResource(if (running) R.drawable.ic_cruz_blanca else android.R.drawable.ic_media_play)
        play.setColorFilter(Color.WHITE)
        play.contentDescription = if (running) "Detener escáner" else "Iniciar escáner"
        scanLabel.text = when {
            pending -> "Un momento…"
            running -> "Escáner activo"
            else -> "Escáner detenido"
        }
        scanHint.text = when {
            pending -> ""
            running -> "Abrí Uber Driver. Tocá ✕ para detener."
            !overlay || !accessibility -> "Tocá ▶ para configurar los permisos que faltan."
            else -> "Tocá ▶ para empezar."
        }
        permissionSummary.text = "Ventana flotante: " + (if (overlay) "activa" else "pendiente") +
            "  ·  Lectura de pantalla: " + (if (accessibility) "activa" else "pendiente")
        diagnostics.text = config.ocrSessionReport.ifBlank { "Todavía no hay un escaneo para revisar." }
        if (config.ocrOverlayResult.isNotBlank()) diagnostics.append("\nVentana: " + config.ocrOverlayResult)
        share.isEnabled = config.ocrSessionReport.isNotBlank()
    }

    private fun toggleScanner() {
        if (pending) return
        if (ImageOfferService.running) {
            pending = true
            updateState()
            try {
                startService(Intent(this, ImageOfferService::class.java).setAction(ImageOfferService.ACTION_STOP))
                main.removeCallbacks(pendingTimeout)
                main.postDelayed(pendingTimeout, 4000)
            } catch (_: RuntimeException) {
                // A visible Activity can still stop its own service, even if Android refused a new command.
                stopService(Intent(this, ImageOfferService::class.java))
                pending = false
                updateState()
            }
            return
        }
        if (!Settings.canDrawOverlays(this) || !accessibilityEnabled()) {
            revealPermissions()
            return
        }
        if (!saveConfig(showToast = false)) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) { notify("Android no tiene disponible la captura."); return }
        pending = true
        updateState()
        try {
            screenConsent.launch(manager.createScreenCaptureIntent())
        } catch (_: RuntimeException) {
            pending = false
            updateState()
            notify("No se pudo abrir el permiso de captura.")
        }
    }

    private fun revealPermissions() {
        setMoreVisible(true)
        updateState()
        notify("Activá los permisos pendientes en Más opciones.")
    }

    private fun setMoreVisible(visible: Boolean) {
        morePanel.visibility = if (visible) View.VISIBLE else View.GONE
        moreToggle.text = if (visible) "Menos opciones  ▴" else "Más opciones  ▾"
    }

    private fun saveConfig(showToast: Boolean): Boolean {
        val km = minimumKm.text.toString().replace(',', '.').toFloatOrNull()
        val hour = minimumHour.text.toString().replace(',', '.').toFloatOrNull()
        val pickup = maximumPickup.text.toString().replace(',', '.').toFloatOrNull()
        val seconds = overlaySeconds.text.toString().toIntOrNull()
        if (km == null || !km.isFinite() || km <= 0f || hour == null || !hour.isFinite() || hour <= 0f ||
            pickup == null || !pickup.isFinite() || pickup < 0f || seconds == null || seconds !in 1..60
        ) {
            notify("Revisá los mínimos, el máximo de recogida y la duración (1 a 60 s).")
            return false
        }
        config.saveAll(minPesosKm = km, minPesosHora = hour, duracionOverlaySeg = seconds,
            maxKmRecogida = pickup, debugMode = false)
        if (showToast) notify("Objetivos guardados")
        return true
    }

    private fun accessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val target = android.content.ComponentName(this, TripAccessibilityService::class.java)
        return enabled.split(':').any { android.content.ComponentName.unflattenFromString(it) == target }
    }

    private fun notify(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun number(value: Float): String = if (value % 1f == 0f) value.toInt().toString() else value.toString()
}
