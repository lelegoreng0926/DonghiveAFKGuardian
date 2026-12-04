package com.donghive.guardian

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal enum class ScreenState { UNKNOWN, PLAYING, STATIC, BLACK, DARK_TEXT, DARK_ACTIVITY, CONTROLS }

internal data class ControlCheck(
    val found: Boolean = false,
    val complete: Boolean = false,
    val nextX: Int? = null,
    val nextY: Int? = null,
    val reason: String = "Kontrol belum terdeteksi"
)

internal data class ProgressCheck(val found: Boolean, val progress: Float, val reason: String)

internal data class ScreenResult(
    val state: ScreenState,
    val label: String,
    val detail: String,
    val darkRatio: Float,
    val brightRatio: Float,
    val motionRatio: Float?,
    val darkForSeconds: Long,
    val controls: ControlCheck,
    val progress: ProgressCheck
)

/** Port Android dari prinsip analisis gambar logic.py v0.5. */
internal class ScreenAnalyzer {
    private var previous: IntArray? = null
    private var lastMotionAt = 0L
    private var stateSince = 0L
    private var darkSince = 0L
    private var previousState: ScreenState? = null
    private var playingStreak = 0

    fun reset() {
        previous = null
        lastMotionAt = 0L
        stateSince = 0L
        darkSince = 0L
        previousState = null
        playingStreak = 0
    }

    fun analyze(bitmap: Bitmap, now: Long = System.currentTimeMillis()): ScreenResult {
        val small = Bitmap.createScaledBitmap(bitmap, 320, 180, true)
        val pixels = IntArray(320 * 180)
        small.getPixels(pixels, 0, 320, 0, 0, 320, 180)
        if (small !== bitmap) small.recycle()

        var sum = 0L
        var darkCount = 0
        var brightCount = 0
        val gray = IntArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val y = ((android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000)
            gray[i] = y
            sum += y
            if (y < 40) darkCount++
            if (y > 90) brightCount++
        }
        val darkRatio = darkCount.toFloat() / gray.size
        val brightRatio = brightCount.toFloat() / gray.size
        val old = previous
        val motion = if (old == null) null else {
            var changed = 0
            for (i in gray.indices) if (abs(gray[i] - old[i]) > 12) changed++
            changed.toFloat() / gray.size
        }
        previous = gray
        if (motion == null || motion >= 0.0005f) lastMotionAt = now

        val controls = detectControls(bitmap)
        var state = when {
            old == null -> ScreenState.UNKNOWN
            controls.found -> ScreenState.CONTROLS
            darkRatio >= 0.93f && brightRatio < 0.0008f -> ScreenState.BLACK
            darkRatio >= 0.93f && (motion ?: 0f) >= 0.0005f -> ScreenState.DARK_ACTIVITY
            darkRatio >= 0.93f -> ScreenState.DARK_TEXT
            (motion ?: 0f) >= 0.0005f -> ScreenState.PLAYING
            now - lastMotionAt >= 8_000L -> ScreenState.STATIC
            else -> ScreenState.PLAYING
        }
        if (state == ScreenState.PLAYING && (previousState == ScreenState.BLACK || previousState == ScreenState.DARK_TEXT || previousState == ScreenState.DARK_ACTIVITY || previousState == ScreenState.CONTROLS)) {
            playingStreak++
            if (playingStreak < 2) state = previousState!!
        } else if (state != ScreenState.PLAYING) playingStreak = 0

        if (darkRatio >= 0.93f || controls.found) {
            if (darkSince == 0L) darkSince = now
        } else darkSince = 0L
        if (state != previousState) stateSince = now
        previousState = state
        val darkFor = if (darkSince == 0L) 0L else (now - darkSince) / 1000L
        val stillFor = (now - lastMotionAt) / 1000L
        val detail = when (state) {
            ScreenState.UNKNOWN -> "Menunggu sampel layar kedua."
            ScreenState.PLAYING -> "Gambar berubah; video dianggap berjalan."
            ScreenState.STATIC -> "Gambar tidak berubah $stillFor detik. Bisa pause atau macet."
            ScreenState.BLACK -> "Layar hitam polos. Belum dianggap akhir episode."
            ScreenState.DARK_TEXT -> "Layar gelap dengan teks/gambar kecil; kandidat akhir episode."
            ScreenState.DARK_ACTIVITY -> "Layar gelap dengan gerakan kecil; mungkin loading/transisi."
            ScreenState.CONTROLS -> controls.reason
        }
        return ScreenResult(state, state.name, detail, darkRatio, brightRatio, motion, darkFor, controls, detectProgress(bitmap))
    }

    private fun detectControls(bitmap: Bitmap): ControlCheck {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 100 || h < 60) return ControlCheck(reason = "Resolusi layar terlalu kecil")
        val y0 = (0.38f * h).toInt()
        val y1 = (0.62f * h).toInt()
        val colCounts = IntArray(w)
        var dark = 0
        var total = 0
        for (y in y0 until y1) for (x in 0 until w) {
            val c = bitmap.getPixel(x, y)
            val gray = (android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000
            total++
            if (gray < 40) dark++
            if (gray > 170) colCounts[x]++
        }
        if (dark.toFloat() / total < 0.90f) return ControlCheck(reason = "Area kontrol tidak cukup gelap")
        val cols = colCounts.indices.filter { colCounts[it] >= 2 }
        if (cols.isEmpty()) return ControlCheck(reason = "Ikon kontrol tidak ditemukan")
        val gap = max(8, (0.025f * w).toInt())
        val groups = mutableListOf<Pair<Int, Int>>()
        var start = cols.first(); var prev = start
        for (x in cols.drop(1)) {
            if (x - prev > gap) { groups.add(start to prev); start = x }
            prev = x
        }
        groups.add(start to prev)
        if (groups.size !in 3..5) return ControlCheck(reason = "Pola ikon tidak cocok (${groups.size} kelompok)")
        val boxes = groups.map { (left, right) ->
            var top = h; var bottom = 0
            for (x in left..right) for (y in y0 until y1) {
                val c = bitmap.getPixel(x, y)
                val gray = (android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000
                if (gray > 170) { top = min(top, y); bottom = max(bottom, y) }
            }
            intArrayOf(left, top, right, bottom)
        }
        val centersY = boxes.map { (it[1] + it[3]) / 2f }
        if ((centersY.maxOrNull() ?: 0f) - (centersY.minOrNull() ?: 0f) > 0.06f * h)
            return ControlCheck(reason = "Ikon tidak sejajar")
        val symmetric = (0 until boxes.size - 2).any { i ->
            val a = boxes[i]; val b = boxes[i + 1]; val c = boxes[i + 2]
            val ax = (a[0] + a[2]) / 2f; val bx = (b[0] + b[2]) / 2f; val cx = (c[0] + c[2]) / 2f
            val heightA = a[3] - a[1] + 1
            val heightC = c[3] - c[1] + 1
            abs((ax + cx) / 2f - bx) <= 0.03f * w && heightC > 0 && heightA.toFloat() / heightC in 0.75f..1.33f
        }
        if (!symmetric) return ControlCheck(reason = "Susunan ikon tidak simetris")
        if (boxes.size != 5) return ControlCheck(found = true, reason = "Ikon muncul, tetapi lima tombol lengkap belum terverifikasi")
        val cx = boxes.map { (it[0] + it[2]) / 2f }
        val complete = abs((cx[0] + cx[4]) / 2f - cx[2]) <= 0.03f * w && abs((cx[1] + cx[3]) / 2f - cx[2]) <= 0.03f * w
        if (!complete) return ControlCheck(found = true, reason = "Lima ikon tidak simetris")
        val next = boxes[4]
        return ControlCheck(true, true, (next[0] + next[2]) / 2, (next[1] + next[3]) / 2, "Lima ikon simetris; tombol Next ditemukan")
    }

    private fun detectProgress(bitmap: Bitmap): ProgressCheck {
        val w = bitmap.width; val h = bitmap.height
        if (w < 200 || h < 120) return ProgressCheck(false, 0f, "Resolusi terlalu kecil")
        val y0 = (0.78f * h).toInt(); val y1 = (0.97f * h).toInt()
        val mask = Array(y1 - y0) { BooleanArray(w) }
        val counts = IntArray(w)
        for (y in y0 until y1) for (x in 0 until w) {
            val c = bitmap.getPixel(x, y)
            val r = android.graphics.Color.red(c); val g = android.graphics.Color.green(c); val b = android.graphics.Color.blue(c)
            if (b > 200 && g > 140 && r < 90) { mask[y - y0][x] = true; counts[x]++ }
        }
        val cols = counts.indices.filter { counts[it] >= 0.02f * h }
        if (cols.isEmpty()) return ProgressCheck(false, 0f, "Thumb bar progres tidak ditemukan")
        val minX = cols.first(); val maxX = cols.last()
        val centerX = (minX + maxX) / 2
        var minY = mask.size; var maxY = -1
        for (y in mask.indices) {
            var found = false
            for (x in minX..maxX) if (mask[y][x]) { found = true; break }
            if (found) { minY = min(minY, y); maxY = max(maxY, y) }
        }
        if (maxY < 0) return ProgressCheck(false, 0f, "Thumb bar progres tidak terbaca")
        val centerY = (minY + maxY) / 2
        val rowStart = max(centerY - 3, 0)
        val rowEnd = min(centerY + 3, mask.lastIndex)
        var left = w
        for (y in rowStart..rowEnd) for (x in 0 until w) if (mask[y][x]) left = min(left, x)
        val span = w - 2 * left
        if (left > 0.2f * w || span < 0.3f * w) return ProgressCheck(false, 0f, "Bentuk bar progres tidak dikenali")
        val progress = ((centerX - left).toFloat() / span).coerceIn(0f, 1f)
        return ProgressCheck(true, progress, "Bar progres ${(progress * 100).toInt()}%")
    }
}
