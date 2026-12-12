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
    class Seg(val start: Long, val end: Long, val dx: Int, val dy: Int, val sp: Float = 1f)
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
    @Volatile private var liveEvents = 0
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
        else "حركات: ${strokes.size}" + (if (useLive) "  ⚡ أحداث: $liveEvents" else "")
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
                    if (isTapLike(s)) {
