package com.donghive.guardian

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var autoNext: CheckBox
    private lateinit var startButton: Button
    private val projectionRequest = 4102
    private var isMonitoring = false
    private val prefs by lazy { getSharedPreferences("guardian", MODE_PRIVATE) }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != GuardianService.ACTION_STATUS) return
            val message = intent.getStringExtra("message") ?: return
            status.text = intent.getStringExtra("status") ?: message
            appendLog(message)
            if (intent.getBooleanExtra("stopped", false)) { isMonitoring = false; startButton.text = "MULAI MONITORING" }
            if (intent.hasExtra("auto")) autoNext.isChecked = intent.getBooleanExtra("auto", false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        val filter = IntentFilter(GuardianService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(receiver, filter)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3001)
        appendLog("Guardian Android siap. Aktifkan Accessibility sebelum memulai.")
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(18))
            setBackgroundColor(0xFF101116.toInt())
        }
        val title = TextView(this).apply {
            text = "DONGHIVE AFK GUARDIAN"
            textSize = 21f; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(title, lp(-1, -2))
        val subtitle = TextView(this).apply {
            text = "ANDROID STANDALONE · ALPHA 1.0"
            textSize = 11f; setTextColor(0xFF9A9BA5.toInt()); setPadding(0, dp(5), 0, dp(18))
        }
        root.addView(subtitle, lp(-1, -2))

        status = TextView(this).apply {
            text = "BERHENTI\nGuardian belum memantau layar"
            textSize = 16f; setTextColor(0xFFFFFFFF.toInt()); setPadding(dp(16), dp(18), dp(16), dp(18))
            setBackgroundColor(0xFF1B1D26.toInt())
        }
        root.addView(status, lp(-1, -2))

        val startRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, dp(4)) }
        startButton = Button(this).apply {
            text = "MULAI MONITORING"
            setOnClickListener { requestCapture() }
        }
        startRow.addView(startButton, LinearLayout.LayoutParams(0, dp(52), 1f))
        val stop = Button(this).apply {
            text = "STOP"
            setOnClickListener { stopGuardian() }
        }
        startRow.addView(stop, LinearLayout.LayoutParams(dp(100), dp(52)).apply { leftMargin = dp(8) })
        root.addView(startRow, lp(-1, -2))

        autoNext = CheckBox(this).apply {
            text = "Aktifkan Auto Next (selalu mati saat aplikasi dibuka)"
            setTextColor(0xFFE7E7EA.toInt()); isChecked = false
            setOnCheckedChangeListener { _, checked ->
                if (checked && !isMonitoring) {
                    isChecked = false
                    Toast.makeText(this@MainActivity, "Mulai monitoring dahulu.", Toast.LENGTH_SHORT).show()
                    return@setOnCheckedChangeListener
                }
                prefs.edit().putBoolean("auto", checked).apply()
                if (isMonitoring) sendService(GuardianService.ACTION_SET_AUTO, checked)
                appendLog(if (checked) "Auto Next diaktifkan." else "Auto Next dimatikan.")
            }
        }
        root.addView(autoNext, lp(-1, -2))

        val access = Button(this).apply {
            text = "AKTIFKAN AKSESIBILITAS"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        root.addView(access, lp(-1, dp(48)))
        val test = Button(this).apply {
            text = "UJI NEXT SEKALI"
            setOnClickListener {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Uji Next sekali")
                    .setMessage("Guardian akan memunculkan kontrol, memverifikasi lima ikon dan bar progres, lalu menekan Next hanya jika seluruh syarat terpenuhi. Lanjutkan saat episode benar-benar selesai?")
                    .setNegativeButton("BATAL", null)
                    .setPositiveButton("LANJUT") { _, _ -> sendService(GuardianService.ACTION_TEST) }
                    .show()
            }
        }
        root.addView(test, lp(-1, dp(48)))

        val logTitle = TextView(this).apply {
            text = "ACTIVITY LOG"; textSize = 12f; setTextColor(0xFF9A9BA5.toInt()); setPadding(0, dp(18), 0, dp(8))
        }
        root.addView(logTitle, lp(-1, -2))
        logView = TextView(this).apply {
            text = "Belum ada aktivitas."
            textSize = 12f; setTextColor(0xFFD0D1D8.toInt()); setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(0xFF191B22.toInt())
        }
        val scroll = ScrollView(this).apply { addView(logView) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val note = TextView(this).apply {
            text = "Catatan: layar harus tetap menyala. Android meminta izin berbagi layar setiap sesi. Hasil deteksi bergantung pada tampilan pemutar Donghive di HP."
            textSize = 11f; setTextColor(0xFF8D8F99.toInt()); setPadding(0, dp(12), 0, 0)
        }
        root.addView(note, lp(-1, -2))
        setContentView(root)
    }

    private fun requestCapture() {
        if (GuardianAccessibilityService.instance == null) {
            Toast.makeText(this, "Aktifkan Aksesibilitas Guardian terlebih dahulu.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), projectionRequest)
    }

    @Deprecated("Deprecated by Android; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == projectionRequest && resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, GuardianService::class.java).apply {
                action = GuardianService.ACTION_START
                putExtra(GuardianService.EXTRA_RESULT_CODE, resultCode)
                putExtra(GuardianService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            isMonitoring = true
            startButton.text = "MONITORING AKTIF"
            appendLog("Izin tangkap layar diberikan. Monitoring dimulai.")
        } else if (requestCode == projectionRequest) appendLog("Izin tangkap layar dibatalkan.")
    }

    private fun stopGuardian() {
        sendService(GuardianService.ACTION_STOP)
        isMonitoring = false
        autoNext.isChecked = false
        prefs.edit().putBoolean("auto", false).apply()
        startButton.text = "MULAI MONITORING"
        status.text = "BERHENTI\nMonitoring dihentikan oleh pengguna"
    }

    private fun sendService(action: String, value: Boolean? = null) {
        val i = Intent(this, GuardianService::class.java).setAction(action)
        if (value != null) i.putExtra("value", value)
        startService(i)
    }

    private fun appendLog(line: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        val old = if (::logView.isInitialized) logView.text.toString() else ""
        if (::logView.isInitialized) logView.text = "[$stamp] $line\n$old".take(7000)
    }

    private fun lp(width: Int, height: Int) = LinearLayout.LayoutParams(width, height)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        super.onDestroy()
    }
}
