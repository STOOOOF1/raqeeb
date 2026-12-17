package app.contkid.kid

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * صوت الجهاز بأمر الوالدين (صوت الوسائط: المقاطع والألعاب والتطبيقات).
 * الإعدادات من صف الطفل في `children`، تصل من الحارس (Guard) فورًا ومن الواجهة (setVolume) عند كل تحميل:
 * - volume_level + volume_set_at: «اضبط الآن» — يُطبَّق المستوى مرة واحدة لكل وقت ضبط جديد.
 * - volume_locked: تثبيت الصوت على volume_level، فأي تغيير من الطفل يُعاد فورًا.
 * - volume_max: أعلى نسبة مسموحة (100 = بلا حد)، فما تجاوزها يُخفض إليها.
 * النسب مئوية (0–100) وتُحوَّل لدرجات الجهاز.
 */
object Volume {
    private const val PREFS = "volume"
    private const val STREAM = AudioManager.STREAM_MUSIC
    private const val ACTION = "android.media.VOLUME_CHANGED_ACTION"
    private var watching = false
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun am(c: Context) = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** النسبة الحالية لصوت الوسائط (0–100) */
    fun percent(c: Context): Int {
        val am = am(c)
        val min = if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(STREAM) else 0
        val max = am.getStreamMaxVolume(STREAM)
        if (max <= min) return 0
        return ((am.getStreamVolume(STREAM) - min) * 100.0 / (max - min)).roundToInt()
    }

    private fun toIndex(am: AudioManager, pct: Int): Int {
        val min = if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(STREAM) else 0
        val max = am.getStreamMaxVolume(STREAM)
        return (min + (max - min) * pct.coerceIn(0, 100) / 100.0).roundToInt()
    }

    private fun setPercent(c: Context, pct: Int) {
        val am = am(c)
        val idx = toIndex(am, pct)
        if (am.getStreamVolume(STREAM) != idx) runCatching { am.setStreamVolume(STREAM, idx, 0) }
    }

    /** إعدادات الصوت من صف الطفل (من الحارس أو من الواجهة). آمنة للتكرار */
    fun configure(c: Context, r: JSONObject) {
        val ctx = c.applicationContext
        fun int(k: String) = if (r.has(k) && !r.isNull(k)) r.optInt(k, -1) else -1
        if (!r.has("volume_max") && !r.has("volume_locked") && !r.has("volume_level")) return // إصدار قاعدة قديم
        val level = int("volume_level")
        val setAt = if (r.isNull("volume_set_at")) "" else r.optString("volume_set_at", "")
        val p = prefs(ctx)
        p.edit()
            .putInt("level", level)
            .putInt("max", int("volume_max").let { if (it < 0) 100 else it })
            .putBoolean("locked", r.optBoolean("volume_locked", false))
            .apply()
        main.post {
            // «اضبط الآن»: مرة واحدة لكل وقت ضبط جديد
            if (level >= 0 && setAt.isNotEmpty() && setAt != p.getString("setAt", "")) {
                p.edit().putString("setAt", setAt).apply()
                setPercent(ctx, level)
            }
            enforce(ctx)
            watch(ctx)
        }
    }

    /** يطبّق الحد الأعلى والتثبيت على المستوى الحالي */
    fun enforce(c: Context) {
        val p = prefs(c)
        val max = p.getInt("max", 100).coerceIn(0, 100)
        val level = p.getInt("level", -1)
        val cur = percent(c)
        val want = when {
            p.getBoolean("locked", false) && level >= 0 -> minOf(level, max)
            cur > max -> max
            else -> return
        }
        // مقارنة بالدرجة لا بالنسبة: التقريب قد يجعل النسبة تختلف قليلًا عن المطلوب
        val am = am(c)
        if (am.getStreamVolume(STREAM) != toIndex(am, want)) setPercent(c, want)
    }

    /** يراقب تغييرات الصوت (أزرار الجهاز أو أي تطبيق) فيعيد الحد والتثبيت فورًا */
    private fun watch(c: Context) {
        if (watching) return
        watching = true
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", STREAM) != STREAM) return
                main.post { enforce(c) }
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, IntentFilter(ACTION), Context.RECEIVER_EXPORTED)
            else c.registerReceiver(r, IntentFilter(ACTION))
        }.onFailure { watching = false }
    }

    /** بعد إعادة تشغيل التطبيق: يُستأنف المراقبة بآخر إعدادات محفوظة */
    fun resume(c: Context) {
        val ctx = c.applicationContext
        main.post { enforce(ctx); watch(ctx) }
    }
}
