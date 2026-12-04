package com.donghive.guardian

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.WindowManager
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max

class GuardianService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var worker: Handler? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val recoveryExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val analyzer = ScreenAnalyzer()
    @Volatile private var latestFrame: Bitmap? = null
    @Volatile private var running = false
    @Volatile private var autoEnabled = false
    @Volatile private var recovering = false
    @Volatile private var stopping = false
    private var lastAnalyzeAt = 0L
    private var cooldownUntil = 0L
    private val autoEvents = ArrayDeque<Long>()
    private var successfulNexts = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startCapture(intent)
            ACTION_STOP -> stopGuardian()
            ACTION_SET_AUTO -> {
                autoEnabled = intent.getBooleanExtra("value", false)
                broadcast(if (autoEnabled) "Auto Next aktif. Menunggu kondisi akhir episode." else "Auto Next dimatikan.", if (autoEnabled) "SIAGA" else "NONAKTIF", auto = autoEnabled)
            }
            ACTION_TEST -> {
                if (!running) broadcast("Monitoring belum dimulai. Tekan Mulai Monitoring dahulu.", "BERHENTI")
                else if (!recovering) {
                    recovering = true
                    recoveryExecutor.execute { performRecovery(manual = true) }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent) {
        if (running) return
        stopping = false
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Memulai pemantauan layar"))
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                   else intent.getParcelableExtra(EXTRA_RESULT_DATA)
        if (data == null) { broadcast("Data izin tangkap layar tidak tersedia.", "ERROR"); stopSelf(); return }
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            val metrics = getScreenMetrics()
            val density = resources.displayMetrics.densityDpi
            workerThread = HandlerThread("GuardianCapture").also { it.start() }
            worker = Handler(workerThread!!.looper)
            imageReader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, android.graphics.PixelFormat.RGBA_8888, 3)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopGuardian() }
            }, worker)
            virtualDisplay = projection?.createVirtualDisplay(
                "DonghiveGuardianCapture", metrics.widthPixels, metrics.heightPixels, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader!!.surface, null, worker
            )
            imageReader?.setOnImageAvailableListener({ reader -> processLatestImage(reader) }, worker)
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DonghiveGuardian:Monitor").apply { acquire() }
            running = true
            autoEnabled = false // safety: always off at service start
            analyzer.reset()
            broadcast("Monitoring aktif. Auto Next masih nonaktif.", "MEMANTAU", auto = false)
            updateNotification("Memantau layar · Auto Next nonaktif")
        } catch (e: Exception) {
            broadcast("Gagal memulai screen capture: ${e.message ?: e.javaClass.simpleName}", "ERROR")
            stopGuardian()
        }
    }

    private fun getScreenMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        return metrics
    }

    private fun processLatestImage(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        var bitmap: Bitmap? = null
        try {
            val plane = image.planes[0]
            val buffer: ByteBuffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val paddedWidth = rowStride / pixelStride
            val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            padded.copyPixelsFromBuffer(buffer)
            if (paddedWidth == image.width) {
                bitmap = padded
            } else {
                bitmap = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
                padded.recycle()
            }
        } catch (e: Exception) {
            broadcast("Gagal membaca frame layar: ${e.message}", "ERROR")
        } finally { image.close() }
        val frame = bitmap ?: return
        val old = latestFrame
        latestFrame = frame
        if (old != null && old !== frame && !old.isRecycled) old.recycle()
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastAnalyzeAt < 1800L) return
        lastAnalyzeAt = now
        val result = try { analyzer.analyze(frame) } catch (e: Exception) {
            broadcast("Analisis layar gagal: ${e.message}", "ERROR"); return
        }
        val motion = result.motionRatio?.let { " · Gerak ${(it * 100).toInt()}%" } ?: ""
        broadcast("${result.label}: ${result.detail} · Gelap ${ (result.darkRatio * 100).toInt()}%$motion", result.label)
        if (autoEnabled && !recovering && android.os.SystemClock.elapsedRealtime() >= cooldownUntil &&
            (result.state == ScreenState.DARK_TEXT || result.state == ScreenState.CONTROLS) && result.darkForSeconds >= AUTO_NEXT_AFTER_SECONDS) {
            val elapsed = android.os.SystemClock.elapsedRealtime()
            while (autoEvents.isNotEmpty() && elapsed - autoEvents.first() > 600_000L) autoEvents.removeFirst()
            if (autoEvents.size >= MAX_NEXTS_PER_10_MIN) {
                autoEnabled = false
                broadcast("Auto Next dihentikan oleh pengaman: batas Next 10 menit tercapai.", "PERLU DICEK", auto = false)
            } else {
                recovering = true
                broadcast("Kondisi akhir terdeteksi. Memulai verifikasi sebelum Next.", "MEMVERIFIKASI")
                recoveryExecutor.execute { performRecovery(manual = false) }
            }
        }
    }

    private fun performRecovery(manual: Boolean) {
        var pressedNext = false
        try {
            val access = GuardianAccessibilityService.instance
            if (access == null) {
                broadcast("Aksesibilitas belum aktif. Next tidak ditekan.", "PERLU AKSESIBILITAS")
                if (!manual) autoEnabled = false
                return
            }
            var frame = latestFrame?.copy(Bitmap.Config.ARGB_8888, false)
            if (frame == null) {
                broadcast("Belum ada tangkapan layar untuk diverifikasi.", "GAGAL")
                return
            }
            val recoveryAnalyzer = ScreenAnalyzer()
            var check = recoveryAnalyzer.analyze(frame)
            if (!check.controls.complete) {
                val x = (frame.width * REVEAL_X).toInt()
                val y = (frame.height * REVEAL_Y).toInt()
                if (!tapAndWait(access, x, y)) {
                    frame.recycle(); broadcast("Tidak bisa melakukan ketukan untuk memunculkan kontrol.", "GAGAL"); return
                }
                Thread.sleep(1400)
                frame.recycle()
                frame = latestFrame?.copy(Bitmap.Config.ARGB_8888, false)
                if (frame == null) { broadcast("Tidak ada frame baru setelah ketukan.", "GAGAL"); return }
                check = recoveryAnalyzer.analyze(frame)
            }
            val controls = check.controls
            if (!controls.complete || controls.nextX == null || controls.nextY == null) {
                broadcast("Next TIDAK ditekan: lima ikon kontrol belum terverifikasi (${controls.reason}).", "VERIFIKASI DITOLAK")
                frame.recycle(); return
            }
            val progress = check.progress
            if (!progress.found || progress.progress < PROGRESS_AT_END) {
                broadcast("Next TIDAK ditekan: bar progres belum terbukti di ujung (${progress.reason}, ${(progress.progress * 100).toInt()}%).", "VERIFIKASI DITOLAK")
                frame.recycle(); return
            }
            val nx = controls.nextX; val ny = controls.nextY
            frame.recycle()
            broadcast("Verifikasi lolos: 5 ikon simetris dan progres ${(progress.progress * 100).toInt()}%. Menekan Next.", "MENEKAN NEXT")
            if (!tapAndWait(access, nx, ny)) {
                broadcast("Ketukan Next gagal dikirim.", "GAGAL"); return
            }
            pressedNext = true
            val elapsed = android.os.SystemClock.elapsedRealtime()
            autoEvents.addLast(elapsed)
            if (verifyNewEpisode()) {
                successfulNexts++
                cooldownUntil = android.os.SystemClock.elapsedRealtime() + COOLDOWN_MS
                broadcast("Auto Next berhasil: episode baru terdeteksi (${successfulNexts}x sesi ini).", "BERHASIL")
            } else {
                // Jangan mengulang klik setelah Next pernah ditekan: mencegah episode terlewati.
                autoEnabled = false
                broadcast("Next sudah ditekan, tetapi episode baru belum terkonfirmasi. Auto Next dimatikan agar tidak melewati episode.", "PERLU DICEK", auto = false)
            }
        } catch (e: Exception) {
            if (pressedNext) autoEnabled = false
            broadcast("Kesalahan proses Next: ${e.message ?: e.javaClass.simpleName}", "ERROR", auto = if (pressedNext) false else null)
        } finally {
            if (!manual && !pressedNext) cooldownUntil = android.os.SystemClock.elapsedRealtime() + 60_000L
            recovering = false
        }
    }

    private fun tapAndWait(access: GuardianAccessibilityService, x: Int, y: Int): Boolean {
        val latch = CountDownLatch(1)
        var success = false
        access.tapScreen(x, y) { ok -> success = ok; latch.countDown() }
        return latch.await(3, TimeUnit.SECONDS) && success
    }

    private fun verifyNewEpisode(): Boolean {
        val verifyAnalyzer = ScreenAnalyzer()
        var brightFrames = 0
        var movingFrames = 0
        val deadline = android.os.SystemClock.elapsedRealtime() + VERIFY_TIMEOUT_MS
        var lastStamp = 0L
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(1900)
            val stamp = lastAnalyzeAt
            if (stamp == lastStamp) continue
            lastStamp = stamp
            val frame = latestFrame?.copy(Bitmap.Config.ARGB_8888, false) ?: continue
            val result = try { verifyAnalyzer.analyze(frame) } finally { frame.recycle() }
            val bright = result.darkRatio < 0.93f && result.state != ScreenState.CONTROLS
            if (bright) brightFrames++ else brightFrames = 0
            if (bright && (result.motionRatio ?: 0f) >= 0.0005f) movingFrames++ else if (!bright) movingFrames = 0
            if (brightFrames >= 3 && movingFrames >= 2) return true
        }
        return false
    }

    private fun stopGuardian() {
        if (stopping) return
        stopping = true
        autoEnabled = false
        running = false
        recovering = false
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null); imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        try { wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        workerThread?.quitSafely()
        workerThread = null
        worker = null
        analyzer.reset()
        latestFrame?.recycle(); latestFrame = null
        broadcast("Monitoring dihentikan. Auto Next dimatikan.", "BERHENTI", auto = false, stopped = true)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun broadcast(message: String, status: String, auto: Boolean? = null, stopped: Boolean = false) {
        val i = Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra("message", message).putExtra("status", status).putExtra("stopped", stopped)
        if (auto != null) i.putExtra("auto", auto)
        sendBroadcast(i)
        if (running) updateNotification("$status · ${if (autoEnabled) "Auto Next aktif" else "Auto Next nonaktif"}")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Guardian Monitoring", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val stop = PendingIntent.getService(this, 99, Intent(this, GuardianService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        val stopIcon = android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause)
        return builder.setContentTitle("Donghive AFK Guardian").setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(stopIcon, "STOP", stop).build())
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        if (running) stopGuardian()
        recoveryExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.donghive.guardian.START"
        const val ACTION_STOP = "com.donghive.guardian.STOP"
        const val ACTION_SET_AUTO = "com.donghive.guardian.SET_AUTO"
        const val ACTION_TEST = "com.donghive.guardian.TEST"
        const val ACTION_STATUS = "com.donghive.guardian.STATUS"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "guardian_monitor"
        private const val NOTIFICATION_ID = 501
        private const val AUTO_NEXT_AFTER_SECONDS = 30L
        private const val MAX_NEXTS_PER_10_MIN = 3
        private const val COOLDOWN_MS = 90_000L
        private const val VERIFY_TIMEOUT_MS = 40_000L
        private const val PROGRESS_AT_END = 0.97f
        private const val REVEAL_X = 0.5f
        private const val REVEAL_Y = 0.30f
    }
}
