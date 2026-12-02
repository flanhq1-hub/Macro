package com.example.macrorec

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var startBtn: TextView
    private lateinit var status: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun pill(color: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(40).toFloat()
    }

    private fun f4(v: Float) = String.format(Locale.US, "%.4f", v)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        actionBar?.hide()
        window.statusBarColor = 0xFF2B3350.toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xFF36405F.toInt())
            setPadding(dp(28), dp(48), dp(28), dp(28))
        }

        val title = TextView(this).apply {
            text = "Macro Recorder"; textSize = 28f; setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            textSize = 14f; setTextColor(0xFFC9CFE6.toInt()); gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        val spacer = View(this)

        startBtn = TextView(this).apply {
            textSize = 18f; setTextColor(0xFF3B3B3B.toInt()); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; background = pill(0xFFF9E076.toInt())
            setOnClickListener { onStartClick() }
        }

        val exp = TextView(this).apply {
            text = "📤 تصدير آخر تسجيل"; textSize = 14f
            setTextColor(0xFF333333.toInt()); gravity = Gravity.CENTER
            background = pill(0xFFFFE3B8.toInt())
            setOnClickListener { exportCurrent() }
        }
        val imp = TextView(this).apply {
            text = "📥 استيراد ماكرو"; textSize = 14f
            setTextColor(0xFF333333.toInt()); gravity = Gravity.CENTER
            background = pill(0xFFCFF5D8.toInt())
            setOnClickListener { importDialog() }
        }
        val shz = TextView(this).apply {
            text = "⚡ تفعيل التسجيل الفوري (Shizuku)"; textSize = 14f
            setTextColor(0xFF333333.toInt()); gravity = Gravity.CENTER
            background = pill(0xFFBFE3FF.toInt())
            setOnClickListener { shizukuStep() }
        }
        val help = TextView(this).apply {
            text = "كيف أستخدمه؟"; textSize = 14f; setTextColor(0xFF333333.toInt())
            gravity = Gravity.CENTER; background = pill(0xFFEDEDF2.toInt())
            setOnClickListener { showHelp() }
        }
        val acc = TextView(this).apply {
            text = "إمكانية الوصول"; textSize = 14f; setTextColor(0xFF333333.toInt())
            gravity = Gravity.CENTER; background = pill(0xFFEDEDF2.toInt())
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(help, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) })
            addView(acc, LinearLayout.LayoutParams(0, dp(46), 1f))
        }
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(exp, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) })
            addView(imp, LinearLayout.LayoutParams(0, dp(46), 1f))
        }

        root.addView(title)
        root.addView(status)
        root.addView(spacer, LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(startBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64)).apply { bottomMargin = dp(12) })
        root.addView(row2, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        root.addView(shz, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply { bottomMargin = dp(12) })
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(24) })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun shizukuRunning() = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
    private fun shizukuGranted() = shizukuRunning() && try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) { false }

    private fun onStartClick() {
        val s = MacroService.instance
        if (s == null) {
            Toast.makeText(this, "فعّل خدمة Macro Recorder من إمكانية الوصول ثم ارجع واضغط START", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else if (s.isBarShown()) {
            s.hideBar(); refresh()
        } else {
            s.showBar(); refresh(); moveTaskToBack(true)
        }
    }

    private fun shizukuStep() {
        if (!shizukuRunning()) {
            val i = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
            startActivity(i ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=moe.shizuku.privileged.api")))
            Toast.makeText(this, "شغّل Shizuku أولًا ثم ارجع هنا واضغط الزر مرة ثانية", Toast.LENGTH_LONG).show()
            return
        }
        if (!shizukuGranted()) {
            try { Shizuku.requestPermission(1) } catch (_: Throwable) {}
            return
        }
        Toast.makeText(this, "Shizuku جاهز ✅ فعّل الوضع الفوري من ⚙ في القائمة العائمة", Toast.LENGTH_LONG).show()
    }

    // ================= تصدير آخر تسجيل =================
    @Suppress("DEPRECATION")
    private fun exportCurrent() {
        try {
            val pr = getSharedPreferences("macro", MODE_PRIVATE)
            val mode = pr.getInt("mode", 0)
            val segTxt = pr.getString("segs", "") ?: ""
            val tapTxt = pr.getString("taps", "") ?: ""
            val strTxt = pr.getString("strokes", "") ?: ""

            val dm = DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(dm)
            val w = maxOf(dm.widthPixels, dm.heightPixels).toFloat()
            val h = minOf(dm.widthPixels, dm.heightPixels).toFloat()

            // حركة الكيبورد + اللمسات
            val kt = StringBuilder(); var nkt = 0
            for (part in segTxt.split(";")) {
                if (part.isBlank()) continue
                val f = part.split(",")
                kt.append("K ${f[0]} ${f[1]} ${f[2]} ${f[3]}\n"); nkt++
            }
            for (line in tapTxt.lines()) {
                if (line.isBlank()) continue
                val parts = line.split("|")
                val pts = parts[1].split(";")
                val p0 = pts.first().split(":")
                val dur = pts.last().split(":")[0]
                kt.append("T ${parts[0]} ${f4(p0[1].toFloat() / w)} ${f4(p0[2].toFloat() / h)} $dur\n"); nkt++
            }

            // حركات اللمس الكاملة (طبقة شفافة / فوري)
            val st = StringBuilder(); var ns = 0
            for (line in strTxt.lines()) {
                if (line.isBlank()) continue
                val parts = line.split("|")
                val pts = parts[1].split(";")
                val step = maxOf(1, pts.size / 40)
                val sb = StringBuilder("S ${parts[0]}")
                for ((i, pt) in pts.withIndex()) {
                    if (i % step != 0 && i != pts.size - 1) continue
                    val f = pt.split(":")
                    sb.append(" ${f[0]},${f4(f[1].toFloat() / w)},${f4(f[2].toFloat() / h)}")
                }
                st.append(sb).append('\n'); ns++
            }

            val body = when {
                mode == 2 && nkt > 0 -> kt
                ns > 0 -> st
                nkt > 0 -> kt
                else -> null
            }
            if (body == null) {
                Toast.makeText(this, "ما فيه تسجيل. سجّل أول من القائمة العائمة", Toast.LENGTH_LONG).show()
                return
            }
            val text = ("MR1\n" + body.toString()).trim()
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("macro", text))
            AlertDialog.Builder(this)
                .setTitle("تم النسخ ✅")
                .setMessage("انتقل للجوال الثاني والصق النص في 📥 استيراد ماكرو.\n\n$text")
                .setPositiveButton("تمام", null)
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر التصدير: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ================= استيراد ماكرو =================
    private fun importDialog() {
        val et = EditText(this).apply {
            hint = "الصق هنا النص اللي نسخته"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 6; maxLines = 10; gravity = Gravity.TOP or Gravity.START
            textDirection = View.TEXT_DIRECTION_LTR
        }
        AlertDialog.Builder(this)
            .setTitle("استيراد ماكرو")
            .setView(et)
            .setPositiveButton("استيراد") { _, _ ->
                val msg = try { doImport(et.text.toString()) } catch (e: Exception) { "تعذر الاستيراد: ${e.message}" }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    @Suppress("DEPRECATION")
    private fun doImport(text: String): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || !lines[0].startsWith("MR1")) return "النص غير صحيح، انسخه كاملًا"

        val dm = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(dm)
        val w = maxOf(dm.widthPixels, dm.heightPixels).toFloat()
        val h = minOf(dm.widthPixels, dm.heightPixels).toFloat()

        val segs = mutableListOf<String>()
        val taps = StringBuilder()
        val strokes = StringBuilder()
        var kc = 0; var tc = 0; var sc = 0
        for (l in lines.drop(1)) {
            val p = l.split(Regex("\\s+"))
            when (p[0]) {
                "K" -> if (p.size >= 5) {
                    segs.add("${p[1].toLong()},${p[2].toLong()},${p[3].toInt()},${p[4].toInt()}"); kc++
                }
                "T" -> if (p.size >= 4) {
                    val t = p[1].toLong()
                    val x = p[2].toFloat() * w
                    val y = p[3].toFloat() * h
                    val d = (if (p.size >= 5) p[4].toLong() else 80L).coerceAtLeast(50L)
                    taps.append("$t|0:$x:$y;$d:$x:$y\n"); tc++
                }
                "S" -> if (p.size >= 3) {
                    val start = p[1].toLong()
                    val pts = mutableListOf<String>()
                    for (k in 2 until p.size) {
                        val f = p[k].split(",")
                        if (f.size < 3) continue
                        pts.add("${f[0].toLong()}:${f[1].toFloat() * w}:${f[2].toFloat() * h}")
                    }
                    if (pts.isNotEmpty()) {
                        // آخر نقطة لازم وقتها أكبر من صفر
                        val last = pts.last().split(":")
                        if (last[0].toLong() < 1L) pts[pts.size - 1] = "1:${last[1]}:${last[2]}"
                        strokes.append("$start|${pts.joinToString(";")}\n"); sc++
                    }
                }
            }
        }
        if (kc + tc + sc == 0) return "ما لقيت حركات في النص"

        val mode = if (kc + tc > 0) 2 else 0
        val pr = getSharedPreferences("macro", MODE_PRIVATE)
        val id = System.currentTimeMillis().toString()
        val n = pr.getInt("mcount", 0) + 1
        val ids = (pr.getString("mids", "") ?: "").split(",").filter { it.isNotBlank() }
        pr.edit()
            .putString("mn_$id", "ماكرو $n 📥")
            .putString("ms_$id", strokes.toString())
            .putString("mt_$id", taps.toString())
            .putString("mg_$id", segs.joinToString(";"))
            .putInt("mm_$id", mode)
            .putString("mj_$id", "")
            .putString("mids", (ids + id).joinToString(","))
            .putInt("mcount", n)
            .apply()
        val what = if (mode == 2) "$kc حركة كيبورد، $tc لمسة" else "$sc حركة لمس"
        return "تم الاستيراد ✅ ($what). افتح القائمة العائمة ← ⚙ ← 📂 المحفوظات"
    }

    private fun refresh() {
        val s = MacroService.instance
        val shz = when {
            shizukuGranted() -> "جاهز ✅"
            shizukuRunning() -> "يعمل لكن بدون صلاحية ⚠"
            else -> "غير شغّال (اختياري)"
        }
        status.text = (if (s == null) "الخدمة غير مفعّلة ❌" else "الخدمة مفعّلة ✅") + "\nShizuku: " + shz
        startBtn.text = if (s != null && s.isBarShown()) "STOP SERVICE" else "START SERVICE"
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle("طريقة الاستخدام")
            .setMessage(
                "1) اضغط START SERVICE وتظهر قائمة عائمة تسحبها لأي مكان.\n\n" +
                "2) اضغط ⏺ وسوّ حركاتك، ثم ⏹ لإنهاء التسجيل. ↶ يحذف آخر حركة، و ⏸ يوقف التسجيل مؤقتًا.\n\n" +
                "3) من ⚙: التكرار (∞ بلا نهاية)، الفاصل بين الدورات، والوضع، وحفظ الماكروهات.\n\n" +
                "الوضع «طبقة شفافة»: بدون Shizuku، واللعبة تتحرك بعد ما ترفع إصبعك.\n" +
                "الوضع «⌨ كيبورد»: تلعب بالكيبورد، وتُعاد الحركة كسحب على العصا.\n" +
                "الوضع «⚡ فوري»: يحتاج Shizuku شغّال.\n\n" +
                "4) اضغط ▶ للتشغيل وتشوف الوقت وعدد الدورات.\n\n" +
                "5) 📤 تصدير: ينسخ آخر تسجيل كنص (كيبورد أو لمس). 📥 استيراد: الصق النص في جوال ثاني، ثم حمّله من 📂 المحفوظات.\n\n" +
                "» تصغّر القائمة، و ✕ تغلقها."
            )
            .setPositiveButton("تمام", null)
            .show()
    }
}
