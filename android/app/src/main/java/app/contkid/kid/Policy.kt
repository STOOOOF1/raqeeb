package app.contkid.kid

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import org.json.JSONObject

/**
 * سياسة القفل التي ترسلها واجهة الطفل (setPolicy) وتطبيقها على النظام.
 * عند كون التطبيق «مالك الجهاز» يُحصر الجهاز في وضع Lock Task ولا يُسمح إلا بالتطبيقات المفتوحة الآن.
 */
object Policy {
    private const val PREFS = "policy"
    private val RESTRICTIONS = listOf("no_factory_reset", "no_safe_boot", "no_add_user", "no_config_date_time")

    private fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun dpm(c: Context) = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    fun admin(c: Context) = ComponentName(c, AdminReceiver::class.java)

    fun isOwner(c: Context): Boolean = dpm(c).isDeviceOwnerApp(c.packageName)
    fun kiosk(c: Context): Boolean = prefs(c).getBoolean("kiosk", true)
    fun allowed(c: Context): Set<String> = prefs(c).getStringSet("allowed", emptySet()) ?: emptySet()

    fun isOpen(c: Context): Boolean {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val until = p.getLong("until", 0)
        val breakAt = p.getLong("breakAt", 0)
        return p.getBoolean("unlocked", false) && until > now && (breakAt == 0L || now < breakAt)
    }

    fun inLockTask(c: Context): Boolean =
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE

    fun save(c: Context, json: String) {
        val o = JSONObject(json)
        val arr = o.optJSONArray("allowed")
        val set = HashSet<String>()
        if (arr != null) for (i in 0 until arr.length()) set.add(arr.getString(i))
        prefs(c).edit()
            .putBoolean("unlocked", o.optBoolean("unlocked", false))
            .putBoolean("kiosk", o.optBoolean("kiosk", true))
            .putLong("until", o.optLong("until", 0))
            .putLong("breakAt", o.optLong("breakAt", 0))
            .putStringSet("allowed", set)
            .apply()
    }

    fun apply(c: Context) {
        val now = System.currentTimeMillis()
        if (isOwner(c)) {
            val dpm = dpm(c)
            val admin = admin(c)
            if (!kiosk(c)) {
                runCatching { dpm.setLockTaskPackages(admin, arrayOf()) }
                runCatching { dpm.clearPackagePersistentPreferredActivities(admin, c.packageName) }
                for (r in RESTRICTIONS) runCatching { dpm.clearUserRestriction(admin, r) }
                suspendApps(c, dpm, admin, null, emptySet())
                prefs(c).edit().putBoolean("appliedOpen", true).apply()
            } else {
                val pkgs = LinkedHashSet<String>()
                pkgs.add(c.packageName)
                pkgs.addAll(listOf("com.google.android.permissioncontroller", "com.android.permissioncontroller", "com.android.server.telecom"))
                (c.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)?.defaultDialerPackage?.let { pkgs.add(it) }
                val keep = HashSet(pkgs) // لا تُعلَّق أبدًا: رقيب والاتصال وشاشة الأذونات
                val open = isOpen(c)
                if (open) pkgs.addAll(allowed(c))
                // لا تُسمح إعدادات الواي فاي هنا أبدًا: الاتصال يتم من داخل التطبيق (Wifi.kt)
                runCatching { dpm.setLockTaskPackages(admin, pkgs.toTypedArray()) }
                if (android.os.Build.VERSION.SDK_INT >= 28) runCatching {
                    dpm.setLockTaskFeatures(
                        admin,
                        DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or
                            DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                            // التطبيقات الحديثة والإشعارات: طريقا عودة إضافيان من داخل لعبة ملء الشاشة
                            DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW or
                            DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS or
                            DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS,
                    )
                }
                val home = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                runCatching { dpm.addPersistentPreferredActivity(admin, home, ComponentName(c, MainActivity::class.java)) }
                for (r in RESTRICTIONS) runCatching { dpm.addUserRestriction(admin, r) }
                // أذونات يمنحها مالك الجهاز بنفسه: الميكروفون، والظهور فوق التطبيقات لزر العودة
                // العائم، والإشعارات لإشعار الحارس القابل للضغط
                for (perm in listOf(
                    android.Manifest.permission.RECORD_AUDIO,
                    android.Manifest.permission.SYSTEM_ALERT_WINDOW,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                )) runCatching {
                    dpm.setPermissionGrantState(admin, c.packageName, perm,
                        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
                }
                suspendApps(c, dpm, admin, !open, keep)
                // لحظة القفل: نأخذ تركيز الصوت فيتوقف أي مشغّل يعمل في الخلفية
                if (!open && prefs(c).getBoolean("appliedOpen", true)) silence(c)
                prefs(c).edit().putBoolean("appliedOpen", open).apply()
            }
        }
        schedule(c, now)
        MainActivity.instance?.syncLockTask()
        ReturnButton.sync(c) // يختفي الزر عند القفل ويظهر والوقت مفتوح خارج الواجهة
    }

    /**
     * تعليق التطبيقات (مالك الجهاز): حين يُقفل الجهاز تُعلَّق التطبيقات المسموحة فتتوقف تمامًا، فلا تعمل في الخلفية
     * ولا تظهر إشعاراتها، ويُرفع التعليق عند الفتح. وتطبيق أزاله الوالدان من المسموح يُعلَّق ولو كان الجهاز مفتوحًا.
     * locked = null: رفع كل تعليق (وضع القفل متوقف).
     *
     * التعليق مؤجَّل ثلاث دقائق لا فوري: تعليق لعبة وهي في المقدمة يقتل عمليتها فجأة قبل أن تحفظ
     * تقدم الطفل (أبنيته في لعبة بناء مثلًا تروح كلها). التأجيل يمنحها onPause والحفظ التلقائي
     * وهي في الخلفية بعد عودة رقيب للأمام، ثم تُعلَّق. وإن فُتح الجهاز قبل التنفيذ أُلغي التعليق.
     */
    private val suspendHandler = Handler(Looper.getMainLooper())
    private var pendingSuspend: Runnable? = null

    private fun suspendApps(c: Context, dpm: DevicePolicyManager, admin: ComponentName, locked: Boolean?, keep: Set<String>) {
        val p = prefs(c)
        val allowed = allowed(c)
        val was = p.getStringSet("suspended", emptySet()) ?: emptySet()
        val last = p.getStringSet("lastAllowed", emptySet()) ?: emptySet()
        val want = HashSet<String>()
        when (locked) {
            null -> {}
            true -> { want.addAll(was); want.addAll(allowed); want.addAll(last) }
            false -> { want.addAll(was); want.addAll(last); want.removeAll(allowed) }
        }
        want.removeAll(keep)
        val on = want - was
        val off = was - want
        if (off.isNotEmpty()) {
            runCatching { dpm.setPackagesSuspended(admin, off.toTypedArray(), false) }
            p.edit().putStringSet("suspended", HashSet(was - off)).apply()
        }
        p.edit().putStringSet("lastAllowed", HashSet(allowed)).apply()
        pendingSuspend?.let { suspendHandler.removeCallbacks(it) }
        pendingSuspend = null
        if (on.isEmpty()) return
        val app = c.applicationContext
        val task = Runnable {
            pendingSuspend = null
            // فُتح الجهاز أو عاد التطبيق للمسموح أثناء المهلة: لا تعليق
            val still = on.filter { !(isOpen(app) && allowed(app).contains(it)) && it != app.packageName }
            if (still.isEmpty()) return@Runnable
            val failed = runCatching {
                dpm(app).setPackagesSuspended(admin(app), still.toTypedArray(), true).toSet()
            }.getOrDefault(still.toSet())
            val done = still.toSet() - failed // تطبيقات يرفض النظام تعليقها (كالمثبّت أو لوحة المفاتيح)
            val cur = prefs(app).getStringSet("suspended", emptySet()) ?: emptySet()
            prefs(app).edit().putStringSet("suspended", HashSet(cur + done)).apply()
        }
        pendingSuspend = task
        suspendHandler.postDelayed(task, 3 * 60_000L)
    }

    /** يطلب تركيز الصوت لحظة القفل: المشغّلات توقف التشغيل عند فقده نهائيًا، ثم نتخلى عنه */
    private fun silence(c: Context) {
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).build()
        runCatching { am.requestAudioFocus(req) }
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { am.abandonAudioFocusRequest(req) } }, 1500)
    }

    /** قفل فوري من الحارس (قفل يدوي من الوالدين) دون انتظار الواجهة؛ الواجهة ترسل السياسة الصحيحة بعدها */
    fun lockNow(c: Context) {
        prefs(c).edit().putBoolean("unlocked", false).apply()
        enforce(c)
    }

    /** يطبّق السياسة ويعيد واجهة الطفل للأمام إن انتهى الوقت المفتوح.
     *  العودة للأمام قبل التطبيق: اللعبة تتلقى onPause وتحفظ تقدمها وهي ما زالت مسموحة،
     *  بدل أن تُنتزع من Lock Task وتُعلَّق وهي في المقدمة فيضيع حفظها */
    fun enforce(c: Context) {
        if (kiosk(c) && !isOpen(c)) bringToFront(c)
        apply(c)
        if (!isOpen(c)) MainActivity.instance?.closeSite()
    }

    fun bringToFront(c: Context) {
        runCatching {
            c.startActivity(Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    /** منبّه عند أقرب موعد (نهاية الوقت، الفاصل) لإعادة القفل ولو كانت الواجهة متوقفة */
    private fun schedule(c: Context, now: Long) {
        val p = prefs(c)
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(c, 1, Intent(c, PolicyReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.cancel(pi)
        val times = mutableListOf<Long>()
        if (p.getBoolean("unlocked", false)) {
            times.add(p.getLong("until", 0))
            times.add(p.getLong("breakAt", 0))
        }
        val next = times.filter { it > now }.minOrNull() ?: return
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        }
    }
}
