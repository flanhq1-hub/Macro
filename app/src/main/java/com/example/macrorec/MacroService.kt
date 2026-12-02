package com.example.macrorec

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.math.hypot

class MacroService : AccessibilityService() {

    companion object {
        @Volatile var instance: MacroService? = null
    }

    class Pt(val t: Long, val x: Float, val y: Float)
    class Stroke(val start: Long, val pts: List<Pt>) {
        val dur: Long get() = maxOf(pts.last().t, 1L)
    }
    class Kev(val t: Long, val code: Int, val down: Boolean)
    class Seg(val start: Long, val end: Long, val dx: Int, val dy: Int)
    class Piece(val x0: Float, val y0: Float, val x1: Float, val y1: Float,
                val dur: Long, val cont: Boolean, val abs: Long)

    private val RED = Color.rgb(255, 95, 95)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private val prefs by lazy { getSharedPreferences("macro", Context.MODE_PRIVATE) }
    private val strokes = java.util.Collections.synchronizedList(mutableListOf<Stroke>())
    private val taps = java.util.Collections.synchronizedList(mutableListOf<Stroke>())
    private val kev = mutableListOf<Kev>()
    private val segs = mutableListOf<Seg>()
    private val held = linkedSetOf<Int>()

    private var root: DragBar? = null
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var bubble: TextView
    private lateinit var rowIdle: LinearLayout
    private lateinit var rowSet: LinearLayout
    private lateinit var rowKb: LinearLayout
    private lateinit var rowSaves: LinearLayout
    private lateinit var rowRec: LinearLayout
    private lateinit var rowPlay: LinearLayout
    private lateinit var tvRep: TextView
    private lateinit var tvInt: TextView
    private lateinit var tvMode: TextView
    private lateinit var tvRad: TextView
    private lateinit var tvCur: TextView
    private lateinit var tvMark: TextView
    private lateinit var tvRecTime: TextView
    private lateinit var tvRecCount: TextView
    private lateinit var tvPlay: TextView
    private lateinit var btnPause: TextView
    private var catcher: View? = null
    private lateinit var catcherLp: WindowManager.LayoutParams
    private var picker: View? = null
    @Volatile private var barRect = Rect()

    private val markers = mutableListOf<TextView>()
    private var pendingMarker: TextView? = null
    private var showMarkers = true
    private var savesOpen = false
    private var curName = ""

    private var barShown = false
    private var collapsed = false
    private var settingsOpen = false
    @Volatile private var recording = false
    @Volatile private var paused = false
    private var playing = false
    private var recStart = 0L
    private var pausedAt = 0L
    private var pausedTotal = 0L
    private var repeatTarget = 0
    private var intervalMs = 500L
    private var modeIdx = 0          // 0 طبقة شفافة، 1 فوري، 2 كيبورد
    private var useLive = false
    private var useKeys = false
    @Volatile private var liveRunning = false
    private var recProc: Process? = null
    private var loops = 0
    private var playStart = 0L
    private var clusters: List<List<Stroke>> = emptyList()
    private var prevEnd = 0L
    private val cpts = mutableListOf<Pt>()
    private var curDown = 0L
    private var joyX = -1f
    private var joyY = -1f
    private var radDp = 80
    private var pieces: List<Piece> = emptyList()
    private var tapList: List<Stroke> = emptyList()
    private var tapFired = BooleanArray(0)
    private var lastKeyStroke: GestureDescription.StrokeDescription? = null
    private var lastEndX = 0f
    private var lastEndY = 0f

    // ================= دورة حياة الخدمة =================
    override fun onServiceConnected() {
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        if (root != null) hideBar()
        load()
        build()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        try { hideBar() } catch (_: Exception) {}
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        try { hideBar() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun isBarShown() = barShown

    fun showBar() {
        if (barShown) return
        root?.let {
            wm.addView(it, lp)
            barShown = true
            updateUi()
        }
    }

    fun hideBar() {
        if (recording) stopRecord()
        if (playing) stopPlay()
        removePicker()
        clearMarkers()
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        barShown = false
    }

    // ================= الدوائر المرقمة =================
    private fun addMarker(px: Float, py: Float, n: Int): TextView? {
        if (!showMarkers || markers.size >= 60) return null
        val size = dp(34)
        val v = TextView(this).apply {
            text = n.toString(); textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(170, 255, 95, 95))
                setStroke(dp(2), Color.WHITE)
            }
        }
        val mlp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        mlp.gravity = Gravity.TOP or Gravity.START
        mlp.x = (px - size / 2f).toInt()
        mlp.y = (py - size / 2f).toInt()
        return try { wm.addView(v, mlp); markers.add(v); v } catch (_: Exception) { null }
    }

    private fun removeMarker(v: TextView?) {
        if (v == null) return
        markers.remove(v)
        try { wm.removeView(v) } catch (_: Exception) {}
    }

    private fun clearMarkers() {
        markers.toList().forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        markers.clear()
        pendingMarker = null
    }

    private fun showAllMarkers(list: List<Stroke>) {
        clearMarkers()
        list.sortedBy { it.start }.forEachIndexed { i, s ->
            addMarker(s.pts.first().x, s.pts.first().y, i + 1)
        }
    }

    // ================= الكيبورد =================
    private fun isMoveKey(c: Int) = when (c) {
        KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_D,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
        else -> false
    }

    private fun vec(keys: Collection<Int>): Pair<Int, Int> {
        var dx = 0; var dy = 0
        for (k in keys) when (k) {
            KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_DPAD_UP -> dy -= 1
            KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_DPAD_DOWN -> dy += 1
            KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_DPAD_LEFT -> dx -= 1
            KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_DPAD_RIGHT -> dx += 1
        }
        return Pair(dx.coerceIn(-1, 1), dy.coerceIn(-1, 1))
    }

    // نمرر المفاتيح للعبة دائمًا (return false) ونسجل بس مفاتيح الحركة
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!(recording && useKeys) || !isMoveKey(event.keyCode)) return false
        val t = SystemClock.uptimeMillis() - recStart - pausedTotal
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (!paused && event.repeatCount == 0 && held.add(event.keyCode))
                kev.add(Kev(t, event.keyCode, true))
        } else if (event.action == KeyEvent.ACTION_UP) {
            if (held.remove(event.keyCode)) kev.add(Kev(t, event.keyCode, false))
        }
        return false
    }

    private fun finalizeKeys(endT: Long) {
        val h = linkedSetOf<Int>()
        var segStart = 0L
        var cur = Pair(0, 0)
        val out = mutableListOf<Seg>()
        for (e in kev.sortedBy { it.t }) {
            if (e.down) h.add(e.code) else h.remove(e.code)
            val nv = vec(h)
            if (nv != cur) {
                if (cur != Pair(0, 0)) out.add(Seg(segStart, e.t, cur.first, cur.second))
                segStart = e.t; cur = nv
            }
        }
        if (cur != Pair(0, 0)) out.add(Seg(segStart, maxOf(endT, segStart + 20), cur.first, cur.second))
        val kept = out.filter { it.end - it.start >= 20 }
        val tapStarts = synchronized(taps) { taps.map { it.start } }
        val base = (kept.map { it.start } + tapStarts).minOrNull() ?: 0L
        segs.clear()
        kept.forEach { segs.add(Seg(it.start - base, it.end - base, it.dx, it.dy)) }
        synchronized(taps) {
            val shifted = taps.map { Stroke(maxOf(it.start - base, 0L), it.pts) }
            taps.clear(); taps.addAll(shifted)
        }
    }

    // ================= الواجهة =================
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(t: String, size: Float = 18f, color: Int = Color.WHITE, onClick: () -> Unit = {}) =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(color); gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { onClick() }
        }

    private fun hor(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        v.forEach { addView(it) }
    }

    private inner class DragBar(c: Context) : LinearLayout(c) {
        private var sx = 0f
        private var sy = 0f
        private var ox = 0
        private var oy = 0
        private var drag = false

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; drag = false }
                MotionEvent.ACTION_MOVE -> if (!drag && hypot(e.rawX - sx, e.rawY - sy) > dp(10)) drag = true
            }
            return drag
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; drag = false }
                MotionEvent.ACTION_MOVE -> {
                    if (!drag && hypot(e.rawX - sx, e.rawY - sy) > dp(10)) drag = true
                    if (drag) {
                        lp.x = ox + (e.rawX - sx).toInt()
                        lp.y = oy + (e.rawY - sy).toInt()
                        try { wm.updateViewLayout(this, lp) } catch (_: Exception) {}
                        post { updateBarRect() }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drag = false
            }
            return true
        }
    }

    private fun build() {
        tvRep = tv("∞", 15f)
        tvInt = tv("500", 15f)
        tvMode = tv("", 14f) { toggleMode() }
        tvRad = tv("80", 15f)
        tvCur = tv("", 12f)
        tvMark = tv("", 13f) {
            showMarkers = !showMarkers
            if (!showMarkers) clearMarkers()
            setLabels(); save()
        }
        tvRecTime = tv("00:00", 16f)
        tvRecCount = tv("حركات: 0", 12f)
        tvPlay = tv("", 14f)
        btnPause = tv("⏸", 20f) { togglePause() }
        bubble = tv("«", 22f) { collapsed = false; updateUi() }

        rowSaves = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        rowIdle = hor(
            tv("»", 22f) { collapsed = true; updateUi() },
            tv("✕", 20f) { hideBar() },
            tv("⏺", 20f, RED) { startRecord() },
            tv("▶", 22f) { startPlay() },
            tv("⚙", 20f) { settingsOpen = !settingsOpen; updateUi() }
        )

        rowKb = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(hor(
                tv("📍 نقطة العصا", 13f) { pickJoystick() },
                tv("نصف القطر", 13f),
                tv("−", 20f) { chRad(-10) }, tvRad, tv("+", 20f) { chRad(10) }
            ))
        }

        rowSet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(hor(
                tv("التكرار", 13f),
                tv("−", 20f) { chRep(-1) }, tvRep, tv("+", 20f) { chRep(1) },
                tv("∞", 18f) { repeatTarget = 0; setLabels(); save() }
            ))
            addView(hor(
                tv("الفاصل ms", 13f),
                tv("−", 20f) { chInt(-100) }, tvInt, tv("+", 20f) { chInt(100) }
            ))
            addView(hor(tv("الوضع", 13f), tvMode))
            addView(rowKb)
            addView(hor(
                tv("💾 حفظ", 13f) { saveCurrent() },
                tv("📂 المحفوظات", 13f) { savesOpen = !savesOpen; refreshSaves(); updateUi() },
                tvMark
            ))
            addView(tvCur)
            addView(rowSaves)
        }

        rowRec = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(hor(
                tv("●", 16f, RED), tvRecTime,
                tv("↶", 22f) { undo() }, btnPause,
                tv("⏹", 22f, RED) { stopRecord() }
            ))
            addView(tvRecCount)
        }

        rowPlay = hor(tvPlay, tv("⏹ إيقاف", 16f, RED) { stopPlay() })

        val r = DragBar(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(215, 52, 60, 92))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.argb(120, 255, 255, 255))
            }
            setPadding(dp(4), dp(2), dp(4), dp(2))
            addView(bubble); addView(rowIdle); addView(rowSet); addView(rowRec); addView(rowPlay)
        }
        root = r

        lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(20); y = dp(160) }

        refreshSaves()
        setLabels()
        updateUi()
    }

    private fun updateBarRect() {
        val r = root ?: return
        if (!barShown) return
        val l = IntArray(2); r.getLocationOnScreen(l)
        val m = dp(12)
        barRect = Rect(l[0] - m, l[1] - m, l[0] + r.width + m, l[1] + r.height + m)
    }

    private fun countText(): String {
        val base = if (useKeys) "ضغطات: ${kev.count { it.down }} ⌨   لمسات: ${taps.size}"
        else "حركات: ${strokes.size}" + (if (useLive) "  ⚡" else "")
        return base + if (paused) "  (متوقف مؤقتًا)" else ""
    }

    private fun updateUi() {
        fun vis(v: View, b: Boolean) { v.visibility = if (b) View.VISIBLE else View.GONE }
        val idle = !recording && !playing
        vis(bubble, collapsed && idle)
        vis(rowIdle, !collapsed && idle)
        vis(rowSet, !collapsed && idle && settingsOpen)
        vis(rowKb, modeIdx == 2)
        vis(rowSaves, savesOpen)
        vis(rowRec, recording)
        vis(rowPlay, playing)
        btnPause.text = if (paused) "▶" else "⏸"
        tvRecCount.text = countText()
        root?.post { updateBarRect() }
    }

    private fun setLabels() {
        tvRep.text = if (repeatTarget == 0) "∞" else repeatTarget.toString()
        tvInt.text = intervalMs.toString()
        tvRad.text = radDp.toString()
        tvMode.text = when (modeIdx) { 1 -> "⚡ فوري"; 2 -> "⌨ كيبورد"; else -> "طبقة شفافة" }
        tvCur.text = if (curName.isBlank()) "الحالي: غير محفوظ" else "الحالي: $curName"
        tvMark.text = if (showMarkers) "الدوائر ✔" else "الدوائر ✖"
    }

    private fun chRep(d: Int) { repeatTarget = maxOf(0, repeatTarget + d); setLabels(); save() }
    private fun chInt(d: Int) { intervalMs = maxOf(0L, intervalMs + d); setLabels(); save() }
    private fun chRad(d: Int) { radDp = (radDp + d).coerceIn(20, 250); setLabels(); save() }

    private fun toggleMode() {
        var n = (modeIdx + 1) % 3
        if (n == 1 && !shizukuReady()) n = 2
        modeIdx = n
        setLabels(); updateUi(); save()
    }

    private fun fmt(ms: Long): String {
        val s = maxOf(ms, 0L) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
        else "%02d:%02d".format(s / 60, s % 60)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (recording) {
                val now = if (paused) pausedAt else SystemClock.uptimeMillis()
                tvRecTime.text = fmt(now - recStart - pausedTotal)
                tvRecCount.text = countText()
            }
            if (playing) {
                tvPlay.text = "⏱ ${fmt(SystemClock.uptimeMillis() - playStart)}\n🔁 $loops" +
                    if (repeatTarget > 0) " / $repeatTarget" else " / ∞"
            }
            if (recording || playing) main.postDelayed(this, 500)
        }
    }

    // ================= Shizuku =================
    private fun shizukuReady(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) { false }

    private fun sh(cmd: String): Process {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        return m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
    }

    @Suppress("DEPRECATION")
    private fun screenInfo(): Triple<Int, Int, Int> {
        val d = (getSystemService(DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
        val dm = DisplayMetrics(); d.getRealMetrics(dm)
        return Triple(dm.widthPixels, dm.heightPixels, d.rotation)
    }

    // ================= نقطة العصا =================
    private fun pickJoystick() {
        settingsOpen = false; updateUi()
        removePicker()
        val v = View(this)
        v.setBackgroundColor(Color.argb(60, 0, 150, 255))
        v.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                joyX = e.rawX; joyY = e.rawY; save()
                removePicker()
                toast("تم تحديد نقطة العصا ✅")
            }
            true
        }
        val plp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(v, plp)
        picker = v
        root?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
            wm.addView(it, lp)
        }
        toast("المس مكان بداية العصا في اللعبة")
    }

    private fun removePicker() {
        picker?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        picker = null
    }

    // ================= التسجيل =================
    private fun startRecord() {
        if (playing) stopPlay()
        useKeys = modeIdx == 2
        useLive = modeIdx == 1 && shizukuReady()
        if (modeIdx == 1 && !useLive) toast("Shizuku غير جاهز، استخدمت الطبقة الشفافة")
        clearMarkers()
        curName = ""
        setLabels()
        cpts.clear(); kev.clear(); held.clear()
        if (useKeys) { segs.clear(); synchronized(taps) { taps.clear() } }
        else synchronized(strokes) { strokes.clear() }
        recording = true; paused = false
        recStart = SystemClock.uptimeMillis(); pausedTotal = 0L
        if (useKeys) {
            addCatcher()
            toast("سجّل: WASD بالكيبورد + ضغطات قصيرة بإصبعك")
        } else if (useLive) startLive() else addCatcher()
        updateUi()
        main.removeCallbacks(ticker); main.post(ticker)
    }

    private fun stopRecord() {
        if (!recording) return
        if (paused) pausedTotal += SystemClock.uptimeMillis() - pausedAt
        val endT = SystemClock.uptimeMillis() - recStart - pausedTotal
        liveRunning = false
        try { recProc?.destroy() } catch (_: Throwable) {}
        recProc = null
        removeCatcher()
        clearMarkers()
        recording = false; paused = false
        if (useKeys) {
            finalizeKeys(endT)
            held.clear()
        } else {
            synchronized(strokes) {
                if (strokes.isNotEmpty()) {
                    val base = strokes.minOf { it.start }
                    val fixed = strokes.map { Stroke(it.start - base, it.pts) }
                    strokes.clear(); strokes.addAll(fixed)
                }
            }
        }
        save()
        toast(if (useKeys) "تم حفظ ${segs.size} حركة كيبورد و ${taps.size} لمسة"
              else "تم حفظ ${strokes.size} حركة")
        useLive = false
        updateUi()
    }

    private fun togglePause() {
        if (!recording) return
        if (!paused) {
            paused = true; pausedAt = SystemClock.uptimeMillis()
            cpts.clear()
            if (useKeys) {
                val t = pausedAt - recStart - pausedTotal
                for (k in held.toList()) kev.add(Kev(t, k, false))
                held.clear()
            }
            if (!useLive) removeCatcher()
        } else {
            pausedTotal += SystemClock.uptimeMillis() - pausedAt
            paused = false
            if (!useLive) addCatcher()
        }
        updateUi()
    }

    private fun undo() {
        if (useKeys) {
            val ld = kev.indexOfLast { it.down }
            val tk = synchronized(taps) { taps.lastOrNull() }
            val keyT = if (ld >= 0) kev[ld].t else -1L
            val tapT = tk?.start ?: -1L
            if (tk != null && tapT >= keyT) {
                synchronized(taps) { if (taps.isNotEmpty()) taps.removeAt(taps.size - 1) }
                removeMarker(markers.lastOrNull())
            } else if (ld >= 0) {
                val code = kev[ld].code
                kev.removeAt(ld)
                var j = ld
                while (j < kev.size && !(!kev[j].down && kev[j].code == code)) j++
                if (j < kev.size) kev.removeAt(j)
                held.remove(code)
            }
        } else {
            val removed = synchronized(strokes) {
                if (strokes.isNotEmpty()) { strokes.removeAt(strokes.size - 1); true } else false
            }
            if (removed) removeMarker(markers.lastOrNull())
        }
        updateUi()
    }

    // ---------- طبقة التقاط اللمس ----------
    private fun addCatcher() {
        val v = View(this)
        v.setBackgroundColor(Color.argb(20, 255, 0, 0))
        v.setOnTouchListener { _, e -> onCatch(e); true }
        catcherLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(v, catcherLp)
        catcher = v
        root?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
            wm.addView(it, lp)
        }
    }

    private fun removeCatcher() {
        catcher?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        catcher = null
    }

    private fun isTapLike(s: Stroke): Boolean {
        val f = s.pts.first()
        val move = s.pts.maxOf { hypot(it.x - f.x, it.y - f.y) }
        return s.dur <= 600L && move <= dp(24)
    }

    private fun onCatch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cpts.clear(); curDown = e.downTime
                cpts.add(Pt(0, e.rawX, e.rawY))
                removeMarker(pendingMarker)
                val n = (if (useKeys) taps.size else strokes.size) + 1
                pendingMarker = addMarker(e.rawX, e.rawY, n)
            }
            MotionEvent.ACTION_MOVE ->
                if (cpts.isNotEmpty()) cpts.add(Pt(e.eventTime - curDown, e.rawX, e.rawY))
            MotionEvent.ACTION_UP -> if (cpts.isNotEmpty()) {
                cpts.add(Pt(maxOf(e.eventTime - curDown, 1L), e.rawX, e.rawY))
                val s = Stroke(maxOf(curDown - recStart - pausedTotal, 0L), cpts.toList())
                cpts.clear()
                if (useKeys) {
                    if (isTapLike(s)) { taps.add(s); pendingMarker = null }
                    else {
                        removeMarker(pendingMarker); pendingMarker = null
                        toast("في وضع الكيبورد ينحفظ الضغط القصير فقط")
                    }
                } else { strokes.add(s); pendingMarker = null }
                updateUi()
                passThrough(s)
            }
            MotionEvent.ACTION_CANCEL -> {
                cpts.clear()
                removeMarker(pendingMarker); pendingMarker = null
            }
        }
    }

    // يعيد الحركة على اللعبة بعد ما ترفع إصبعك عشان تشوف نتيجتها
    private fun passThrough(s: Stroke) {
        val v = catcher ?: return
        catcherLp.flags = catcherLp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm.updateViewLayout(v, catcherLp) } catch (_: Exception) { return }
        val restore: () -> Unit = {
            val c = catcher
            if (c != null && recording && !paused) {
                catcherLp.flags = catcherLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                try { wm.updateViewLayout(c, catcherLp) } catch (_: Exception) {}
            }
        }
        if (!dispatchList(listOf(s), s.start, restore)) restore()
    }

    // ---------- الوضع الفوري (Shizuku + getevent) ----------
    private fun startLive() {
        liveRunning = true
        Thread {
            try { runLive() }
            catch (e: Exception) {
                if (liveRunning) main.post { toast("خطأ بالتسجيل الفوري: ${e.message}"); stopRecord() }
            }
        }.start()
    }

    private fun runLive() {
        val p0 = sh("getevent -lp")
        val info = p0.inputStream.bufferedReader().readText(); p0.waitFor()
        var cur: String? = null; var dev: String? = null
        var cx = 0; var cy = 0; var mx = 0; var my = 0
        val rx = Regex("ABS_MT_POSITION_X.*max (\\d+)"); val ry = Regex("ABS_MT_POSITION_Y.*max (\\d+)")
        for (line in info.lines()) {
            val l = line.trim()
            if (l.startsWith("add device")) { cur = l.substringAfter(": ").trim(); cx = 0; cy = 0 }
            rx.find(l)?.let { cx = it.groupValues[1].toInt() }
            ry.find(l)?.let { cy = it.groupValues[1].toInt() }
            if (dev == null && cx > 0 && cy > 0) { dev = cur; mx = cx; my = cy }
        }
        if (dev == null) { main.post { toast("ما لقيت شاشة اللمس"); stopRecord() }; return }

        var si = screenInfo()
        fun conv(x: Int, y: Int): Pair<Float, Float> {
            val (w, h, rot) = si
            val fx = x / mx.toFloat(); val fy = y / my.toFloat()
            return when (rot) {
                0 -> Pair(fx * w, fy * h)
                1 -> Pair(fy * w, (1 - fx) * h)
                2 -> Pair((1 - fx) * w, (1 - fy) * h)
                else -> Pair((1 - fy) * w, fx * h)
            }
        }

        val p = sh("getevent -lt $dev"); recProc = p
        val re = Regex("\\[\\s*(\\d+)\\.(\\d+)\\]\\s+(?:/dev/\\S+:\\s+)?(EV_\\w+)\\s+(\\w+)\\s+(\\w+)")
        val N = 10
        val x = IntArray(N); val y = IntArray(N)
        val act = BooleanArray(N); val down = BooleanArray(N); val up = BooleanArray(N)
        val dirty = BooleanArray(N); val skip = BooleanArray(N)
        val st = LongArray(N); val raw = arrayOfNulls<MutableList<Pt>>(N)
        var slot = 0

        fun flush(t: Long) {
            for (s in 0 until N) {
                if (down[s]) {
                    si = screenInfo()
                    act[s] = true; down[s] = false; dirty[s] = true
                    raw[s] = mutableListOf(); st[s] = t
                    val (sx, sy) = conv(x[s], y[s])
                    skip[s] = paused || barRect.contains(sx.toInt(), sy.toInt())
                }
                if (act[s] && dirty[s]) {
                    val (sx, sy) = conv(x[s], y[s])
                    raw[s]!!.add(Pt(t - st[s], sx, sy))
                }
                dirty[s] = false
                if (up[s]) {
                    if (act[s] && !skip[s] && raw[s]!!.isNotEmpty()) {
                        strokes.add(Stroke(st[s], raw[s]!!.toList()))
                        val fp = raw[s]!!.first()
                        val n = strokes.size
                        main.post { addMarker(fp.x, fp.y, n) }
                    }
                    act[s] = false; up[s] = false
                }
            }
        }

        val reader = p.inputStream.bufferedReader()
        while (liveRunning) {
            val line = reader.readLine() ?: break
            val m = re.find(line) ?: continue
            val t = m.groupValues[1].toLong() * 1000 + m.groupValues[2].toLong() / 1000
            val type = m.groupValues[3]; val code = m.groupValues[4]; val v = m.groupValues[5]
            if (type == "EV_ABS") when (code) {
                "ABS_MT_SLOT" -> slot = v.toLong(16).toInt().coerceIn(0, N - 1)
                "ABS_MT_TRACKING_ID" -> if (v.equals("ffffffff", true)) up[slot] = true else down[slot] = true
                "ABS_MT_POSITION_X" -> { x[slot] = v.toLong(16).toInt(); dirty[slot] = true }
                "ABS_MT_POSITION_Y" -> { y[slot] = v.toLong(16).toInt(); dirty[slot] = true }
            } else if (type == "EV_SYN" && code == "SYN_REPORT") flush(t)
        }
    }

    // ================= التشغيل =================
    private fun buildClusters(list: List<Stroke>): List<List<Stroke>> {
        val maxD = GestureDescription.getMaxGestureDuration()
        val maxN = GestureDescription.getMaxStrokeCount()
        val out = mutableListOf<MutableList<Stroke>>()
        var cs = 0L; var ce = 0L
        for (s in list.sortedBy { it.start }) {
            val c = out.lastOrNull()
            val e = s.start + minOf(s.dur, maxD)
            if (c != null && s.start < ce && c.size < maxN && e - cs <= maxD) { c.add(s); ce = maxOf(ce, e) }
            else { out.add(mutableListOf(s)); cs = s.start; ce = e }
        }
        return out
    }

    private fun startPlay() {
        if (recording) stopRecord()
        if (modeIdx == 2) { startPlayKeys(); return }
        val list = synchronized(strokes) { strokes.toList() }
        if (list.isEmpty()) { toast("ما فيه تسجيل، اضغط ⏺ أول"); return }
        clusters = buildClusters(list)
        playing = true; loops = 0; prevEnd = 0L; playStart = SystemClock.uptimeMillis()
        showAllMarkers(list)
        updateUi()
        main.removeCallbacks(ticker); main.post(ticker)
        runCluster(0)
    }

    private fun stopPlay() {
        playing = false
        main.removeCallbacksAndMessages(null)
        releaseHeld()
        clearMarkers()
        updateUi()
    }

    private fun runCluster(i: Int) {
        if (!playing) return
        val maxD = GestureDescription.getMaxGestureDuration()
        val c = clusters[i]
        val cs = c.minOf { it.start }
        val ce = c.maxOf { it.start + minOf(it.dur, maxD) }
        val gap = if (i == 0) 0L else maxOf(cs - prevEnd, 0L)
        main.postDelayed({
            if (!playing) return@postDelayed
            val after: () -> Unit = { prevEnd = ce; nextCluster(i) }
            if (!dispatchList(c, cs, after)) { stopPlay(); toast("تعذر تنفيذ الحركة") }
        }, gap)
    }

    private fun nextCluster(i: Int) {
        if (!playing) return
        if (i + 1 < clusters.size) { runCluster(i + 1); return }
        loops++
        if (repeatTarget > 0 && loops >= repeatTarget) {
            val n = loops
            stopPlay(); toast("انتهى: $n دورة"); return
        }
        prevEnd = 0L
        main.postDelayed({ runCluster(0) }, intervalMs)
    }

    private fun path(s: Stroke, w: Int, h: Int): Path {
        val p = Path(); var lx = -1f; var ly = -1f; var first = true
        for (pt in s.pts) {
            val x = pt.x.coerceIn(0f, (w - 1).toFloat())
            val y = pt.y.coerceIn(0f, (h - 1).toFloat())
            if (first) { p.moveTo(x, y); first = false }
            else if (x != lx || y != ly) p.lineTo(x, y)
            lx = x; ly = y
        }
        return p
    }

    private fun dispatchList(list: List<Stroke>, base: Long, done: () -> Unit): Boolean {
        val maxD = GestureDescription.getMaxGestureDuration()
        val (w, h, _) = screenInfo()
        val b = GestureDescription.Builder()
        for (s in list) b.addStroke(
            GestureDescription.StrokeDescription(path(s, w, h), s.start - base, minOf(s.dur, maxD)))
        return dispatchGesture(b.build(), object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done() }
            override fun onCancelled(d: GestureDescription?) { done() }
        }, null)
    }

    private fun fireTap(t: Stroke) { dispatchList(listOf(t), t.start) {} }

    // ---------- إعادة حركة الكيبورد (سحب على العصا) + اللمسات ----------
    private fun buildPieces(): List<Piece> {
        val (w, h, _) = screenInfo()
        val cxp = if (joyX >= 0) joyX else w * 0.2f
        val cyp = if (joyY >= 0) joyY else h * 0.72f
        val r = radDp * resources.displayMetrics.density
        val list = segs.sortedBy { it.start }
        val out = mutableListOf<Piece>()
        var lastX = cxp; var lastY = cyp; var inStroke = false
        for ((i, s) in list.withIndex()) {
            val len = hypot(s.dx.toFloat(), s.dy.toFloat())
            if (len == 0f) continue
            val tx = (cxp + s.dx / len * r).coerceIn(1f, w - 2f)
            val ty = (cyp + s.dy / len * r).coerceIn(1f, h - 2f)
            val tx1 = if (tx < w - 3f) tx + 1f else tx - 1f
            val dur = maxOf(s.end - s.start, 30L)
            val next = list.getOrNull(i + 1)
            val gap = if (next != null) maxOf(next.start - (s.start + dur), 0L) else 0L
            val contNext = next != null && gap <= 80L
            val sx = if (inStroke) lastX else cxp
            val sy = if (inStroke) lastY else cyp
            val ramp = minOf(60L, dur)
            val sp = mutableListOf<Piece>()
            var abs = s.start
            sp.add(Piece(sx, sy, tx, ty, ramp, true, abs)); abs += ramp
            var remain = dur - ramp
            var curX = tx
            while (remain > 0) {
                val d = minOf(remain, 50000L); remain -= d
                val toX = if (curX == tx) tx1 else tx
                sp.add(Piece(curX, ty, toX, ty, d, true, abs)); abs += d
                curX = toX
            }
            val last = sp.last()
            sp[sp.size - 1] = Piece(last.x0, last.y0, last.x1, last.y1, last.dur, contNext, last.abs)
            out.addAll(sp)
            inStroke = contNext
            lastX = last.x1; lastY = last.y1
        }
        return out
    }

    private fun startPlayKeys() {
        tapList = synchronized(taps) { taps.sortedBy { it.start } }
        tapFired = BooleanArray(tapList.size)
        if (segs.isEmpty() && tapList.isEmpty()) { toast("ما فيه تسجيل كيبورد، اضغط ⏺ أول"); return }
        pieces = if (segs.isEmpty()) emptyList() else buildPieces()
        if (pieces.isEmpty() && tapList.isEmpty()) { toast("ما فيه حركة صالحة"); return }
        playing = true; loops = 0; playStart = SystemClock.uptimeMillis()
        if (tapList.isNotEmpty()) showAllMarkers(tapList)
        updateUi()
        main.removeCallbacks(ticker); main.post(ticker)
        beginLoop()
    }

    private fun beginLoop() {
        if (!playing) return
        java.util.Arrays.fill(tapFired, false)
        if (pieces.isEmpty()) {
            var endT = 0L
            for ((k, t) in tapList.withIndex()) {
                tapFired[k] = true
                main.postDelayed({ if (playing) fireTap(t) }, t.start)
                endT = maxOf(endT, t.start + t.dur)
            }
            main.postDelayed({ endLoop() }, endT + 50)
            return
        }
        val a0 = pieces[0].abs
        for ((k, t) in tapList.withIndex()) {
            if (t.start < a0) {
                tapFired[k] = true
                main.postDelayed({ if (playing) fireTap(t) }, t.start)
            }
        }
        main.postDelayed({ dispatchPiece(0, null) }, a0)
    }

    private fun endLoop() {
        if (!playing) return
        loops++
        if (repeatTarget > 0 && loops >= repeatTarget) {
            val n = loops
            stopPlay(); toast("انتهى: $n دورة"); return
        }
        main.postDelayed({ beginLoop() }, intervalMs)
    }

    private fun dispatchPiece(i: Int, prev: GestureDescription.StrokeDescription?) {
        if (!playing) return
        val p = pieces[i]
        val path = Path().apply { moveTo(p.x0, p.y0); lineTo(p.x1, p.y1) }
        val sd = try {
            if (prev == null) GestureDescription.StrokeDescription(path, 0, p.dur, p.cont)
            else prev.continueStroke(path, 0, p.dur, p.cont)
        } catch (e: Exception) {
            stopPlay(); toast("تعذر تنفيذ الحركة: ${e.message}"); return
        }
        lastKeyStroke = if (p.cont) sd else null
        lastEndX = p.x1; lastEndY = p.y1

        // نحط اللمسات اللي وقتها داخل هذي القطعة في نفس الإيماءة عشان ما تقطع حركة العصا
        val b = GestureDescription.Builder().addStroke(sd)
        val (w, h, _) = screenInfo()
        val nextAbs = if (p.cont && i + 1 < pieces.size) pieces[i + 1].abs else p.abs + p.dur
        for ((k, t) in tapList.withIndex()) {
            if (tapFired[k]) continue
            if (t.start >= p.abs && t.start < nextAbs) {
                tapFired[k] = true
                val d = minOf(t.dur, p.dur).coerceAtLeast(1L)
                val off = minOf(t.start - p.abs, p.dur - d).coerceAtLeast(0L)
                try {
                    b.addStroke(GestureDescription.StrokeDescription(path(t, w, h), off, d))
                } catch (_: Exception) {}
            }
        }

        val ok = dispatchGesture(b.build(), object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) {
                if (!playing) return
                if (p.cont) dispatchPiece(i + 1, sd) else afterPiece(i)
            }
            override fun onCancelled(d: GestureDescription?) {
                if (playing) { stopPlay(); toast("تم إلغاء الحركة") }
            }
        }, null)
        if (!ok) { stopPlay(); toast("تعذر تنفيذ الحركة") }
    }

    // بعد قطعة ما بعدها استمرار: نشغّل لمسات الفراغ وننتظر القطعة اللي بعدها
    private fun afterPiece(i: Int) {
        if (!playing) return
        val p = pieces[i]
        val end = p.abs + p.dur
        val last = i + 1 >= pieces.size
        val limit = if (last) Long.MAX_VALUE else pieces[i + 1].abs
        var tailEnd = end
        for ((k, t) in tapList.withIndex()) {
            if (tapFired[k]) continue
            if (t.start >= end && t.start < limit) {
                tapFired[k] = true
                main.postDelayed({ if (playing) fireTap(t) }, maxOf(t.start - end, 0L))
                if (last) tailEnd = maxOf(tailEnd, t.start + t.dur)
            }
        }
        if (!last) main.postDelayed({ dispatchPiece(i + 1, null) }, maxOf(limit - end, 0L))
        else main.postDelayed({ endLoop() }, maxOf(tailEnd - end, 0L) + 50)
    }

    // يرفع الإصبع لو وقفت الإعادة والعصا لسه ممسوكة
    private fun releaseHeld() {
        val s = lastKeyStroke ?: return
        lastKeyStroke = null
        try {
            val path = Path().apply { moveTo(lastEndX, lastEndY); lineTo(lastEndX + 1f, lastEndY) }
            val g = GestureDescription.Builder().addStroke(s.continueStroke(path, 0, 1, false)).build()
            dispatchGesture(g, null, null)
        } catch (_: Exception) {}
    }

    // ================= حفظ الماكروهات =================
    private fun ids(): List<String> =
        (prefs.getString("mids", "") ?: "").split(",").filter { it.isNotBlank() }

    private fun saveCurrent() {
        val has = synchronized(strokes) { strokes.isNotEmpty() } ||
            synchronized(taps) { taps.isNotEmpty() } || segs.isNotEmpty()
        if (!has) { toast("ما فيه تسجيل تحفظه"); return }
        val id = System.currentTimeMillis().toString()
        val n = prefs.getInt("mcount", 0) + 1
        val name = "ماكرو $n"
        prefs.edit()
            .putString("mn_$id", name)
            .putString("ms_$id", encode(synchronized(strokes) { strokes.toList() }))
            .putString("mt_$id", encode(synchronized(taps) { taps.toList() }))
            .putString("mg_$id", encodeSegs())
            .putInt("mm_$id", modeIdx)
            .putString("mj_$id", "$joyX,$joyY,$radDp")
            .putString("mids", (ids() + id).joinToString(","))
            .putInt("mcount", n)
            .apply()
        curName = name
        toast("تم حفظ «$name»")
        save(); refreshSaves(); setLabels()
    }

    private fun loadMacro(id: String) {
        if (recording || playing) return
        try {
            synchronized(strokes) { strokes.clear(); decode(prefs.getString("ms_$id", "") ?: "", strokes) }
            synchronized(taps) { taps.clear(); decode(prefs.getString("mt_$id", "") ?: "", taps) }
            decodeSegs(prefs.getString("mg_$id", "") ?: "")
            modeIdx = prefs.getInt("mm_$id", 0)
            val j = (prefs.getString("mj_$id", "") ?: "").split(",")
            if (j.size == 3) { joyX = j[0].toFloat(); joyY = j[1].toFloat(); radDp = j[2].toInt() }
            curName = prefs.getString("mn_$id", "") ?: ""
            save(); setLabels(); updateUi()
            toast("تم تحميل «$curName»")
        } catch (_: Exception) { toast("تعذر تحميل الماكرو") }
    }

    private fun deleteMacro(id: String) {
        val name = prefs.getString("mn_$id", "") ?: ""
        prefs.edit()
            .remove("mn_$id").remove("ms_$id").remove("mt_$id")
            .remove("mg_$id").remove("mm_$id").remove("mj_$id")
            .putString("mids", ids().filter { it != id }.joinToString(","))
            .apply()
        if (name == curName) curName = ""
        refreshSaves(); setLabels()
    }

    private fun refreshSaves() {
        rowSaves.removeAllViews()
        val list = ids().reversed().take(6)
        if (list.isEmpty()) {
            rowSaves.addView(tv("ما فيه ماكروهات محفوظة", 12f))
            return
        }
        for (id in list) {
            val name = prefs.getString("mn_$id", "؟") ?: "؟"
            rowSaves.addView(hor(
                tv("📂 $name", 14f) { loadMacro(id) },
                tv("🗑", 16f) { deleteMacro(id) }
            ))
        }
    }

    // ================= الحفظ =================
    private fun encode(list: List<Stroke>): String {
        val sb = StringBuilder()
        for (s in list) {
            sb.append(s.start).append('|')
            sb.append(s.pts.joinToString(";") { "${it.t}:${it.x}:${it.y}" })
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun decode(txt: String, into: MutableList<Stroke>) {
        for (line in txt.lines()) {
            if (line.isBlank()) continue
            val parts = line.split("|")
            val pts = parts[1].split(";").map {
                val p = it.split(":")
                Pt(p[0].toLong(), p[1].toFloat(), p[2].toFloat())
            }
            into.add(Stroke(parts[0].toLong(), pts))
        }
    }

    private fun encodeSegs(): String =
        segs.joinToString(";") { "${it.start},${it.end},${it.dx},${it.dy}" }

    private fun decodeSegs(st: String) {
        segs.clear()
        for (part in st.split(";")) {
            if (part.isBlank()) continue
            val f = part.split(",")
            segs.add(Seg(f[0].toLong(), f[1].toLong(), f[2].toInt(), f[3].toInt()))
        }
    }

    private fun save() {
        val sl = synchronized(strokes) { strokes.toList() }
        val tl = synchronized(taps) { taps.toList() }
        prefs.edit()
            .putString("strokes", encode(sl))
            .putString("taps", encode(tl))
            .putString("segs", encodeSegs())
            .putInt("rep", repeatTarget)
            .putLong("int", intervalMs)
            .putInt("mode", modeIdx)
            .putFloat("joyX", joyX)
            .putFloat("joyY", joyY)
            .putInt("rad", radDp)
            .putBoolean("mark", showMarkers)
            .putString("cur", curName)
            .apply()
    }

    private fun load() {
        try {
            repeatTarget = prefs.getInt("rep", 0)
            intervalMs = prefs.getLong("int", 500L)
            modeIdx = prefs.getInt("mode", 0)
            joyX = prefs.getFloat("joyX", -1f)
            joyY = prefs.getFloat("joyY", -1f)
            radDp = prefs.getInt("rad", 80)
            showMarkers = prefs.getBoolean("mark", true)
            curName = prefs.getString("cur", "") ?: ""
            decodeSegs(prefs.getString("segs", "") ?: "")
            synchronized(strokes) { strokes.clear(); decode(prefs.getString("strokes", "") ?: "", strokes) }
            synchronized(taps) { taps.clear(); decode(prefs.getString("taps", "") ?: "", taps) }
        } catch (_: Exception) {
            synchronized(strokes) { strokes.clear() }
            synchronized(taps) { taps.clear() }
            segs.clear()
        }
    }

    private fun toast(m: String) = main.post { Toast.makeText(this, m, Toast.LENGTH_SHORT).show() }
}
