package app.contkid.kid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * الحارس: خدمة دائمة (Foreground Service) تُبقي تطبيق الطفل حيًّا، وتفتح اتصالًا أصليًّا بـ Supabase Realtime
 * مستقلًّا عن الواجهة، فتصل قرارات الوالدين فورًا ولو كانت الواجهة متوقفة في الخلفية والطفل داخل تطبيق آخر:
 * - القفل اليدوي (force_lock) والإغلاق الكامل لبقية اليوم (day_lock_at) يُطبَّقان هنا مباشرة دون انتظار الواجهة.
 * - أي تغيير آخر في وقته (إلغاء إذن، عقوبة، تصفير، إيقاف القفل…) يوقظ الواجهة لتعيد الحساب وترسل السياسة.
 *
 * لا يجدّد الحارس الجلسة بنفسه (رمز التجديد يُستهلك مرة واحدة، فتجديده هنا يُبطل جلسة الواجهة)،
 * بل تمرّر الواجهة كل رمز جديد عبر setAuth، فيرسله الحارس للخادم.
 */
class Guard : Service() {
    companion object {
        private const val CHANNEL = "guard"
        private const val TOPIC = "realtime:raqeeb-guard"
        // أعمدة تتغير كل دقيقة (النبضة والاستخدام) ولا تؤثر على القفل: لا توقظ الواجهة
        private val VOLATILE = setOf("last_seen", "device_info", "usage_day", "usage_secs", "usage_alert_day", "updated_at", "apps_refresh_at")
        @Volatile private var running: Guard? = null

        private fun prefs(c: Context) = c.getSharedPreferences("guard", Context.MODE_PRIVATE)

        /** تستدعيها الواجهة عند الدخول وعند كل تجديد للرمز وعند الخروج (token فارغ) */
        fun configure(c: Context, json: String) {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return
            prefs(c).edit()
                .putString("url", o.optString("url"))
                .putString("key", o.optString("key"))
                .putString("token", o.optString("token"))
                .putString("child", o.optString("child"))
                .apply()
            val g = running
            if (g != null) g.main.post { g.onConfig() } else start(c)
        }

        /** يبدأ الخدمة على جهاز مُدار (مالك الجهاز)؛ غيره لا يُقفل أصلًا */
        fun start(c: Context) {
            if (!Policy.isOwner(c)) return
            runCatching { c.startForegroundService(Intent(c, Guard::class.java)) }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private var ws: WebSocket? = null
    private var wsToken = ""
    private var wsChild = ""
    private var ref = 0
    private var backoff = 5_000L
    private var childSig: String? = null

    private val heartbeat = object : Runnable {
        override fun run() {
            send(JSONObject().put("topic", "phoenix").put("event", "heartbeat").put("payload", JSONObject()))
            main.postDelayed(this, 25_000)
        }
    }
    private val reconnect = Runnable { connect() }
    private val wakeUi = Runnable { MainActivity.instance?.js("window.ckWake && window.ckWake()") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        goForeground()
        Volume.resume(this)
        onConfig()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        return START_STICKY
    }

    override fun onDestroy() {
        running = null
        main.removeCallbacksAndMessages(null)
        ws?.close(1000, null)
        ws = null
        super.onDestroy()
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "حماية رقيب", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
        // الإشعار نفسه طريق عودة: ضغطه من شريط الإشعارات يعيد الطفل لواجهة رقيب من داخل أي لعبة
        val back = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("رقيب يعمل")
            .setContentText("اضغط للعودة إلى رقيب")
            .setContentIntent(back)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_shield), "🏠 العودة إلى رقيب", back).build())
            .setOngoing(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(1, n)
        }
    }

    // ================= الاتصال =================
    private fun onConfig() {
        val p = prefs(this)
        val token = p.getString("token", "").orEmpty()
        val child = p.getString("child", "").orEmpty()
        if (token.isEmpty() || child.isEmpty()) { disconnect(); return }
        if (ws != null && child == wsChild) {
            // رمز جديد بعد تجديد الواجهة: يُرسل للقناة القائمة
            if (token != wsToken) { wsToken = token; send(msg("access_token", JSONObject().put("access_token", token))) }
            return
        }
        disconnect()
        connect()
    }

    private fun connect() {
        main.removeCallbacks(reconnect)
        val p = prefs(this)
        val url = p.getString("url", "").orEmpty()
        val key = p.getString("key", "").orEmpty()
        val token = p.getString("token", "").orEmpty()
        val child = p.getString("child", "").orEmpty()
        if (url.isEmpty() || key.isEmpty() || token.isEmpty() || child.isEmpty()) return
        wsToken = token
        if (child != wsChild) childSig = null
        wsChild = child
        val wsUrl = url.trimEnd('/').replaceFirst("https://", "wss://") + "/realtime/v1/websocket?apikey=" + key + "&vsn=1.0.0"
        ws = runCatching { http.newWebSocket(Request.Builder().url(wsUrl).build(), Listener()) }.getOrNull()
        if (ws == null) retryLater()
    }

    private fun disconnect() {
        main.removeCallbacks(reconnect)
        main.removeCallbacks(heartbeat)
        ws?.close(1000, null)
        ws = null
    }

    /** انقطع الاتصال أو رُفض الانضمام (كرمز منتهٍ): إعادة المحاولة بمهلة متزايدة حتى دقيقة */
    private fun retryLater() {
        main.removeCallbacks(heartbeat)
        ws?.cancel()
        ws = null
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, backoff)
        backoff = minOf(backoff * 2, 60_000L)
    }

    private fun msg(event: String, payload: JSONObject) = JSONObject().put("topic", TOPIC).put("event", event).put("payload", payload)

    private fun send(o: JSONObject) {
        ref++
        o.put("ref", ref.toString())
        ws?.send(o.toString())
    }

    private fun change(table: String, filter: String) =
        JSONObject().put("event", "*").put("schema", "public").put("table", table).put("filter", filter)

    private fun join() {
        val mine = "child_id=eq.$wsChild"
        val config = JSONObject()
            .put("broadcast", JSONObject().put("ack", false).put("self", false))
            .put("presence", JSONObject().put("key", ""))
            .put("postgres_changes", JSONArray()
                .put(change("children", "id=eq.$wsChild"))
                .put(change("grants", mine))
                .put(change("penalties", mine)))
            .put("private", false)
        send(msg("phx_join", JSONObject().put("config", config).put("access_token", wsToken)))
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            main.post {
                if (ws !== webSocket) return@post
                backoff = 5_000L
                join()
                main.removeCallbacks(heartbeat)
                main.postDelayed(heartbeat, 25_000)
                wake() // ما فات أثناء الانقطاع
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            main.post { if (ws === webSocket) onMessage(text) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            main.post { if (ws === webSocket) retryLater() }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            main.post { if (ws === webSocket) retryLater() }
        }
    }

    private fun onMessage(text: String) {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (o.optString("topic") != TOPIC) return
        val payload = o.optJSONObject("payload") ?: JSONObject()
        when (o.optString("event")) {
            "postgres_changes" -> payload.optJSONObject("data")?.let { onChange(it) }
            "phx_reply" -> if (payload.optString("status") == "error") retryLater()
            "phx_close", "phx_error" -> retryLater()
        }
    }

    // ================= التغييرات =================
    private fun onChange(data: JSONObject) {
        val record = data.optJSONObject("record")
        if (data.optString("table") == "children" && record != null) {
            val sig = sigOf(record)
            if (sig == childSig) return // نبضة أو إبلاغ استخدام: لا شيء يخص القفل
            childSig = sig
            Volume.configure(this, record) // صوت الجهاز بأمر الوالدين: يُطبَّق فورًا ولو كانت الواجهة متوقفة
            // قفل يدوي من الوالدين: يُطبَّق فورًا دون انتظار الواجهة
            if ((record.optBoolean("force_lock", false) || dayLocked(record)) && Policy.kiosk(this)) Policy.lockNow(this)
        }
        wake()
    }

    /** إغلاق كامل لبقية اليوم (day_lock_at من يوم الجهاز الحالي): يُقفل فورًا، والواجهة تعرض شاشة الإغلاق وعدّادها */
    private fun dayLocked(r: JSONObject): Boolean {
        val at = r.optString("day_lock_at", "")
        if (at.isEmpty() || at == "null") return false
        return runCatching {
            val zone = java.time.ZoneId.systemDefault()
            java.time.OffsetDateTime.parse(at).atZoneSameInstant(zone).toLocalDate() == java.time.LocalDate.now(zone)
        }.getOrDefault(false)
    }

    private fun sigOf(r: JSONObject): String {
        val keys = r.keys().asSequence().filter { it !in VOLATILE }.sorted()
        return keys.joinToString("|") { it + "=" + r.opt(it) }
    }

    /** يوقظ الواجهة لتعيد التحميل والحساب (تُدمج التغييرات المتلاحقة في إيقاظ واحد) */
    private fun wake() {
        main.removeCallbacks(wakeUi)
        main.postDelayed(wakeUi, 500)
    }
}
