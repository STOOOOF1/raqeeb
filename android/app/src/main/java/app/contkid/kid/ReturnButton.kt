package app.contkid.kid

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

/**
 * زر «🏠 رقيب» عائم فوق التطبيقات المسموحة (الألعاب خاصة): كثير من الألعاب ملء الشاشة
 * وتخفي أزرار النظام، وإيماءة الرئيسية في التابلتات لا تعمل دائمًا داخل Lock Task،
 * فيعلق الطفل داخل اللعبة. هذا الزر يعيده لواجهة رقيب بضغطة، ويُسحب لتغيير مكانه
 * إن غطّى زرًا في اللعبة. يظهر فقط والجهاز مفتوح والكشك يعمل وواجهة رقيب ليست في المقدمة،
 * ويختفي عند القفل أو انتهاء الوقت أو العودة لرقيب.
 * يحتاج إذن «الظهور فوق التطبيقات»؛ مالك الجهاز يحاول منحه في Policy.apply،
 * وإن تعذّر بقيت بدائل: زر التطبيقات الحديثة (Overview) وإشعار الحارس القابل للضغط.
 */
object ReturnButton {
    private val main = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private var params: WindowManager.LayoutParams? = null

    /** يزامن ظهور الزر مع السياسة الحالية؛ يُستدعى عند تغيّرها وعند مغادرة الواجهة أو العودة إليها */
    fun sync(c: Context) {
        val app = c.applicationContext
        main.post {
            val want = Policy.isOwner(app) && Policy.kiosk(app) && Policy.isOpen(app) &&
                !MainActivity.foreground && Settings.canDrawOverlays(app)
            if (want) show(app) else hide(app)
        }
    }

    fun hide(c: Context) {
        val app = c.applicationContext
        main.post { hideNow(app) }
    }

    private fun hideNow(c: Context) {
        val v = view ?: return
        view = null
        params = null
        runCatching { (c.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) }
    }

    private fun show(c: Context) {
        if (view != null) return
        val density = c.resources.displayMetrics.density
        fun dp(n: Int) = (n * density).toInt()
        val btn = TextView(c).apply {
            text = "🏠 رقيب"
            setTextColor(Color.WHITE)
            textSize = 17f
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#0F766E"))
                setStroke(dp(2), Color.WHITE)
            }
            elevation = dp(6).toFloat()
            contentDescription = "العودة إلى رقيب"
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = dp(16)
            y = dp(28)
        }
        // ضغطة تعيد لرقيب، وسحب ينقل الزر بعيدًا عن أزرار اللعبة
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        btn.setOnTouchListener { v, e ->
            val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (abs(dx) + abs(dy) > dp(12)) moved = true
                    if (moved) {
                        // الجاذبية BOTTOM|END: زيادة x/y تحرك الزر للداخل
                        lp.x = (startX - dx).coerceAtLeast(0)
                        lp.y = (startY - dy).coerceAtLeast(0)
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        hideNow(c)
                        Policy.bringToFront(c)
                    }
                    true
                }
                else -> false
            }
        }
        runCatching {
            (c.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(btn, lp)
            view = btn
            params = lp
        }
    }
}
