package com.personal.rentabilidad

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** User-started projection; no screenshot or raw OCR is ever written to storage. */
class ImageOfferService : Service() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var config: ConfigManager
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var recognizerUsed = false
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var released = false
    private var working = false
    private var visible = true
    private val cadence = ImageScanCadence()
    private var framePending = false
    private var lastOffer: ImageOffer? = null
    private var lastOfferedAt = 0L
    private val diagnostics = ImageScanDiagnostics()
    private var lastReport = 0L
    private var retryPending = false
    private val retryFrame = Runnable { retryPending = false; readPendingFrame() }
    private var pixels: java.nio.ByteBuffer? = null

    private val callbacks = object : MediaProjection.Callback() {
        override fun onStop() { stopSession("FINALIZADO_POR_ANDROID") }
        override fun onCapturedContentResize(width: Int, height: Int) {
            try { resize(width, height) } catch (_: RuntimeException) {
                stopSession("ESCANER_IMAGEN_ERROR_TAMAÑO")
            }
        }
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) { visible = isVisible }
    }

    override fun onCreate() {
        super.onCreate()
        config = ConfigManager(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSession("APAGADO_MANUALMENTE")
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null || intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        config.ocrOverlayResult = ""
        diagnostics.session = "INICIANDO"
        saveReport(force = true)
        try {
            foreground()
            val manager = requireNotNull(getSystemService(MediaProjectionManager::class.java))
            val session = manager.getMediaProjection(intent?.getIntExtra(EXTRA_RESULT, 0) ?: 0, data)
                ?: error("No projection")
            projection = session
            session.registerCallback(callbacks, ui)
            val wm = requireNotNull(getSystemService(WindowManager::class.java))
            val metric = resources.displayMetrics
            val bounds = if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds else null
            val width = bounds?.width() ?: metric.widthPixels
            val height = bounds?.height() ?: metric.heightPixels
            val initial = createReader(width, height)
            reader = initial
            display = session.createVirtualDisplay(
                "SoyRentableOCR", initial.width, initial.height, metric.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, initial.surface, null, ui
            ) ?: error("No display")
            running = true
            diagnostics.session = "ACTIVO"
            saveReport(force = true)
            announceState()
        } catch (_: Exception) {
            stopSession("ESCANER_IMAGEN_ERROR_INICIO")
        }
        return START_NOT_STICKY
    }

    private fun createReader(width: Int, height: Int): ImageReader {
        val factor = minOf(1f, 2300f / maxOf(width, height))
        return ImageReader.newInstance(
            (width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1),
            PixelFormat.RGBA_8888, 2
        ).also { it.setOnImageAvailableListener(::onImage, ui) }
    }

    private fun resize(width: Int, height: Int) {
        val target = display ?: return
        if (width <= 0 || height <= 0 || released) return
        val next = createReader(width, height)
        val previous = reader
        try {
            target.resize(next.width, next.height, resources.displayMetrics.densityDpi)
            target.surface = next.surface
            reader = next
        } catch (e: RuntimeException) {
            next.close()
            throw e
        }
        framePending = false
        previous?.close()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Build.VERSION.SDK_INT < 34) {
            val metric = resources.displayMetrics
            try { resize(metric.widthPixels, metric.heightPixels) } catch (_: RuntimeException) {
                stopSession("ESCANER_IMAGEN_ERROR_TAMAÑO")
            }
        }
    }

    private fun onImage(source: ImageReader) {
        if (released || source !== reader) return
        framePending = true
        readPendingFrame()
    }

    private fun readPendingFrame() {
        if (released || !running || !framePending || working) return
        val source = reader ?: return
        val now = SystemClock.elapsedRealtime()
        val wait = cadence.waitMs(now)
        if (wait > 0L) {
            if (!retryPending) {
                retryPending = true
                ui.postDelayed(retryFrame, wait)
            }
            return
        }
        ui.removeCallbacks(retryFrame)
        retryPending = false
        framePending = false
        val image = try { source.acquireLatestImage() } catch (_: IllegalStateException) { null } ?: return
        cadence.sampledAt(now)
        val bitmap = try {
            diagnostics.frames++
            if (!running || !visible || !TripAccessibilityService.uberInForeground()) {
                diagnostics.skippedFocus++
                saveReport()
                return
            }
            diagnostics.uberFrames++
            saveReport()
            toBitmap(image)
        } catch (_: RuntimeException) {
            diagnostics.errors++
            note("OCR_ERROR_IMAGEN", always = true)
            return
        } finally { image.close() }
        working = true
        try {
            recognizerUsed = true
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    if (!released && visible && SystemClock.elapsedRealtime() - now <= 3_000L &&
                        TripAccessibilityService.uberInForeground()) {
                        val lines = result.textBlocks.flatMap { it.lines }
                            .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
                            .map { it.text }
                        diagnostics.ocrResults++
                        if (lines.isNotEmpty()) diagnostics.textResults++
                        diagnostics.observe(UberImageOffer.shape(lines))
                        val offer = UberImageOffer.parse(lines)
                        if (offer != null) {
                            diagnostics.offers++
                            note("OCR_OFERTA_COMPLETA")
                            show(offer, now)
                        } else {
                            note(if (lines.isEmpty()) "OCR_SIN_TEXTO" else "OCR_SIN_OFERTA_COMPLETA")
                        }
                    }
                }
                .addOnFailureListener { if (!released) { diagnostics.errors++; note("OCR_ERROR_LECTURA", always = true) } }
                .addOnCompleteListener {
                    bitmap.recycle()
                    working = false
                    readPendingFrame()
                }
        } catch (_: RuntimeException) {
            bitmap.recycle()
            working = false
            diagnostics.errors++
            note("OCR_ERROR_LECTURA", always = true)
        }
    }

    private fun toBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val rowBytes = image.width * 4
        check(plane.pixelStride == 4 && plane.rowStride >= rowBytes)
        val bytes = plane.buffer.duplicate()
        val limit = bytes.limit()
        val capacity = rowBytes * image.height
        val source = if (plane.rowStride == rowBytes && limit >= capacity) {
            bytes.position(0)
            bytes
        } else {
            // The final row may omit its trailing padding; reuse one view for all rows.
            val packed = pixels?.takeIf { it.capacity() == capacity }
                ?: java.nio.ByteBuffer.allocateDirect(capacity).also { pixels = it }
            packed.clear()
            for (y in 0 until image.height) {
                val start = y * plane.rowStride
                bytes.limit(limit)
                bytes.position(start)
                bytes.limit(start + rowBytes)
                packed.put(bytes)
            }
            packed.rewind()
            packed
        }
        return Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).also { bitmap ->
            try {
                bitmap.copyPixelsFromBuffer(source)
            } catch (e: RuntimeException) {
                bitmap.recycle()
                throw e
            }
        }
    }

    private fun show(offer: ImageOffer, sampledAt: Long) {
        val now = SystemClock.elapsedRealtime()
        if (offer == lastOffer && now - lastOfferedAt < 12_000) return
        if (!Settings.canDrawOverlays(this)) { note("OCR_SIN_PERMISO_VENTANA"); return }
        val result = ProfitCalculator.calculate(offer.fare, offer.totalKm, offer.totalMin, config, offer.pickupKm)
        val overlay = Intent(this, OverlayService::class.java).apply {
            putExtra(OverlayService.EXTRA_AUTO_DETECTED, true)
            putExtra(OverlayService.EXTRA_OCR_DETECTED, true)
            putExtra(OverlayService.EXTRA_OCR_SAMPLE_TIME, sampledAt)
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
            ContextCompat.startForegroundService(this, overlay)
            lastOffer = offer
            lastOfferedAt = now
            diagnostics.overlayRequests++
            note("OCR_VENTANA_SOLICITADA", always = true)
        } catch (_: RuntimeException) { note("OCR_ERROR_VENTANA") }
    }

    private fun foreground() {
        val nm = requireNotNull(getSystemService(NotificationManager::class.java))
        val channel = "soyrentable_image_scan"
        nm.createNotificationChannel(NotificationChannel(channel, "Lector de imagen Uber", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, ImageOfferService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("SoyRentable: lector de imagen")
            .setContentText("Analiza Uber en este teléfono. No guarda imágenes.")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Detener", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1901, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1901, notification)
    }

    private fun note(status: String, always: Boolean = false) {
        diagnostics.lastRead = status
        saveReport(force = always)
    }

    private fun saveReport(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastReport < 1500L) return
        lastReport = now
        config.ocrSessionReport = diagnostics.report()
    }

    private fun stopSession(status: String) {
        if (released) return
        diagnostics.session = status
        saveReport(force = true)
        releaseSession()
        stopSelf()
    }

    private fun announceState() {
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
    }

    private fun releaseSession() {
        if (released) return
        if (diagnostics.session == "ACTIVO" || diagnostics.session == "INICIANDO") {
            diagnostics.session = "SERVICIO_CERRADO"
            saveReport(force = true)
        }
        released = true
        framePending = false
        ui.removeCallbacks(retryFrame)
        val hadScanner = running
        running = false
        display?.release()
        display = null
        reader?.close()
        reader = null
        projection?.unregisterCallback(callbacks)
        projection?.stop()
        projection = null
        pixels = null
        if (recognizerUsed) recognizer.close()
        if (hadScanner) stopService(Intent(this, OverlayService::class.java))
        announceState()
    }

    override fun onDestroy() { releaseSession(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STATE_CHANGED = "com.personal.rentabilidad.SCANNER_STATE_CHANGED"
        const val ACTION_START = "com.personal.rentabilidad.OCR_START"
        const val ACTION_STOP = "com.personal.rentabilidad.OCR_STOP"
        const val EXTRA_RESULT = "projection_result"
        const val EXTRA_DATA = "projection_data"
        var running = false
            private set
    }
}
