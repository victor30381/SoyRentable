package com.personal.rentabilidad

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.text.NumberFormat
import java.util.Locale

/**
 * Servicio en primer plano que dibuja la tarjeta flotante tipo semáforo sobre otras apps.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var configManager: ConfigManager
    private var overlayView: View? = null

    private val handler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable = Runnable {
        removeOverlay()
        stopSelf()
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        configManager = ConfigManager(this)
        startAsForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val tarifa = intent.getFloatExtra(EXTRA_TARIFA, 0f)
        val kmTotales = intent.getFloatExtra(EXTRA_KM_TOTALES, 0f)
        val minutosTotales = intent.getFloatExtra(EXTRA_MINUTOS_TOTALES, 0f)
        val pesosKm = intent.getFloatExtra(EXTRA_PESOS_KM, 0f)
        val pesosHora = intent.getFloatExtra(EXTRA_PESOS_HORA, 0f)
        val statusName = intent.getStringExtra(EXTRA_STATUS) ?: ProfitabilityStatus.ROJO.name
        val status = runCatching { ProfitabilityStatus.valueOf(statusName) }
            .getOrDefault(ProfitabilityStatus.ROJO)
        val kmRecogida = intent.getFloatExtra(EXTRA_KM_RECOGIDA, -1f)
        val excedeRecogida = intent.getBooleanExtra(EXTRA_EXCEDE_RECOGIDA, false)
        val tieneTiempo = intent.getBooleanExtra(EXTRA_TIENE_TIEMPO, minutosTotales > 0f)

        showOverlay(
            tarifa = tarifa,
            kmTotales = kmTotales,
            minutosTotales = minutosTotales,
            pesosKm = pesosKm,
            pesosHora = pesosHora,
            status = status,
            kmRecogida = if (kmRecogida >= 0f) kmRecogida else null,
            excedeRecogida = excedeRecogida,
            tieneTiempo = tieneTiempo,
            autoDetected = intent.getBooleanExtra(EXTRA_AUTO_DETECTED, false),
            ocrDetected = intent.getBooleanExtra(EXTRA_OCR_DETECTED, false),
            ocrSampleTime = intent.getLongExtra(EXTRA_OCR_SAMPLE_TIME, 0L)
        )

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoDismissRunnable)
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        val channelId = CHANNEL_ID
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "SoyRentable Overlay",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Muestra la tarjeta flotante de rentabilidad sobre Uber y DiDi"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("SoyRentable activo")
            .setContentText("Analizando rentabilidad del viaje")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun showOverlay(
        tarifa: Float,
        kmTotales: Float,
        minutosTotales: Float,
        pesosKm: Float,
        pesosHora: Float,
        status: ProfitabilityStatus,
        kmRecogida: Float?,
        excedeRecogida: Boolean,
        tieneTiempo: Boolean,
        autoDetected: Boolean,
        ocrDetected: Boolean,
        ocrSampleTime: Long
    ) {
        handler.removeCallbacks(autoDismissRunnable)
        removeOverlay()

        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.overlay_card, null)

        val container = view.findViewById<LinearLayout>(R.id.overlayContainer)
        val tvStatus = view.findViewById<TextView>(R.id.tvOverlayStatus)
        val tvTarifa = view.findViewById<TextView>(R.id.tvOverlayTarifa)
        val tvPesosKm = view.findViewById<TextView>(R.id.tvOverlayPesosKm)
        val tvPesosHora = view.findViewById<TextView>(R.id.tvOverlayPesosHora)
        val tvDetalle = view.findViewById<TextView>(R.id.tvOverlayDetalle)
        val btnClose = view.findViewById<ImageButton>(R.id.btnCloseOverlay)

        val (bgColor, textColor, label) = when (status) {
            ProfitabilityStatus.VERDE -> Triple(Color.parseColor("#1B5E20"), Color.WHITE, "ACEPTAR")
            ProfitabilityStatus.ROJO -> Triple(Color.parseColor("#B71C1C"), Color.WHITE, "RECHAZAR")
        }

        val background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 28f
            setColor(bgColor)
            setStroke(3, Color.argb(90, 255, 255, 255))
        }
        container.background = background

        tvStatus.text = label
        tvStatus.setTextColor(textColor)

        tvTarifa.text = "Tarifa: ${formatCurrency(tarifa)}"
        tvTarifa.setTextColor(textColor)

        tvPesosKm.text = "${formatCurrency(pesosKm)} / km"
        tvPesosKm.setTextColor(textColor)

        tvPesosHora.text = if (tieneTiempo) {
            "${formatCurrency(pesosHora)} / h"
        } else {
            "Sin tiempo"
        }
        tvPesosHora.setTextColor(textColor)

        val kmText = String.format(Locale("es", "AR"), "%.1f", kmTotales)
        val partes = mutableListOf(
            "$kmText km"
        )
        if (tieneTiempo) {
            val minText = String.format(Locale("es", "AR"), "%.0f", minutosTotales)
            partes.add("$minText min")
        } else {
            partes.add("sin duración")
        }
        if (kmRecogida != null) {
            val recText = String.format(Locale("es", "AR"), "%.1f", kmRecogida)
            partes.add(
                if (excedeRecogida) {
                    "Recogida: $recText km (máx)"
                } else {
                    "Recogida: $recText km"
                }
            )
        }
        tvDetalle.text = partes.joinToString("  •  ")
        tvDetalle.setTextColor(textColor)

        btnClose.setColorFilter(textColor)
        btnClose.setOnClickListener {
            handler.removeCallbacks(autoDismissRunnable)
            removeOverlay()
            stopSelf()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 70
        }

        overlayView = view
        val added = runCatching {
            windowManager.addView(view, params)
        }.isSuccess

        if (ocrDetected) {
            val elapsed = SystemClock.elapsedRealtime() - ocrSampleTime
            configManager.ocrOverlayResult = when {
                !added -> "ANDROID_RECHAZÓ_LA_VENTANA"
                ocrSampleTime > 0L && elapsed >= 0L -> "ANDROID_AGREGÓ_LA_VENTANA (lectura a cartel: ${elapsed} ms)"
                else -> "ANDROID_AGREGÓ_LA_VENTANA"
            }
        }
        if (autoDetected) {
            configManager.lastPipelineStatus = if (added) "OVERLAY_AGREGADO" else "ANDROID_NO_ADMITIO_OVERLAY"
        }

        if (!added) {
            overlayView = null
            stopSelf()
            return
        }

        val durationSec = configManager.duracionOverlaySeg.coerceIn(1, 60)
        handler.postDelayed(autoDismissRunnable, durationSec * 1000L)
    }

    private fun removeOverlay() {
        overlayView?.let { view ->
            runCatching { windowManager.removeView(view) }
            overlayView = null
        }
    }

    private fun formatCurrency(value: Float): String {
        val nf = NumberFormat.getIntegerInstance(Locale("es", "AR"))
        return "$ ${nf.format(value.toDouble())}"
    }

    companion object {
        private const val CHANNEL_ID = "soy_rentable_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        const val EXTRA_OCR_DETECTED = "extra_ocr_detected"
        const val EXTRA_OCR_SAMPLE_TIME = "extra_ocr_sample_time"
        const val EXTRA_AUTO_DETECTED = "extra_auto_detected"
        const val EXTRA_TARIFA = "extra_tarifa"
        const val EXTRA_KM_TOTALES = "extra_km_totales"
        const val EXTRA_MINUTOS_TOTALES = "extra_minutos_totales"
        const val EXTRA_PESOS_KM = "extra_pesos_km"
        const val EXTRA_PESOS_HORA = "extra_pesos_hora"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_KM_RECOGIDA = "extra_km_recogida"
        const val EXTRA_EXCEDE_RECOGIDA = "extra_excede_recogida"
        const val EXTRA_TIENE_TIEMPO = "extra_tiene_tiempo"
    }
}
