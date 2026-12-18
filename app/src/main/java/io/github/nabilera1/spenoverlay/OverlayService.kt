package io.github.nabilera1.spenoverlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 화면 위에 두 개의 창을 띄우는 포그라운드 서비스.
 *
 *  1) 필기 창: 화면 전체를 덮는 투명한 InkView.
 *  2) 툴바 창: 작은 떠 있는 버튼 모음 (이동 / 펜·통과 / 색 / 지우개 / 전체 삭제 / 닫기).
 *
 * [중요] 안드로이드는 손가락이 처음 닿는 순간(ACTION_DOWN) 그 터치 전체를 받을 "창 하나"를
 * 정합니다. 그래서 한 창이 "펜은 받고 손가락은 아래 앱으로 넘기기"를 할 수 없습니다.
 * 대신 두 가지 모드를 둡니다.
 *  - 펜 모드: 필기 창이 터치를 받음 → S Pen·손가락·마우스로 쓰기
 *  - 통과 모드: 필기 창에 FLAG_NOT_TOUCHABLE → 모든 터치가 아래 앱으로 (확대/스크롤 가능)
 *    Android 12+ 보안 규칙 때문에 통과 모드에서는 창 투명도를 0.8 이하로 낮춰야
 *    아래 앱이 터치를 받을 수 있습니다. (필기가 살짝 옅어 보이는 이유)
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "SPenOverlay"
        const val ACTION_STOP = "io.github.nabilera1.spenoverlay.STOP"
        private const val CHANNEL_ID = "overlay"
        private const val NOTIFICATION_ID = 1

        /** 메인 화면에서 "실행 중" 표시용. */
        @Volatile
        var isRunning = false
            private set

        private val PEN_COLORS = intArrayOf(
            Color.rgb(0xE5, 0x39, 0x35), // 빨강
            Color.rgb(0x1E, 0x88, 0xE5), // 파랑
            Color.rgb(0x21, 0x21, 0x21), // 검정
            Color.rgb(0x43, 0xA0, 0x47), // 초록
        )
    }

    private lateinit var windowManager: WindowManager

    private var inkView: InkView? = null
    private var inkParams: WindowManager.LayoutParams? = null
    private var toolbar: LinearLayout? = null
    private var toolbarParams: WindowManager.LayoutParams? = null

    private var penMode = true
    private var colorIndex = 0

    private lateinit var modeButton: TextView
    private lateinit var eraserButton: TextView
    private lateinit var colorButton: TextView

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        // 포그라운드 서비스는 시작 후 바로 startForeground 를 불러야 합니다.
        startForegroundCompat()

        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission missing; stopping.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (inkView == null) {
            try {
                addInkWindow()
                addToolbarWindow()
                applyMode()
                isRunning = true
            } catch (e: Exception) {
                // 예: 권한이 막 취소된 경우 WindowManager 가 BadTokenException 등을 던질 수 있음
                Log.e(TAG, "Failed to add overlay windows", e)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        removeWindowSafely(toolbar)
        removeWindowSafely(inkView)
        toolbar = null
        inkView = null
        super.onDestroy()
    }

    private fun removeWindowSafely(view: View?) {
        if (view == null) return
        try {
            windowManager.removeView(view)
        } catch (e: IllegalArgumentException) {
            // 이미 제거된 경우
        }
    }

    // ---------------------------------------------------------------- 알림

    private fun startForegroundCompat() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.channel_name),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pen)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.notif_stop), stop).build()
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    // ---------------------------------------------------------------- 필기 창

    private fun addInkWindow() {
        val view = InkView(this).apply { penColor = PEN_COLORS[colorIndex] }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // 상태바/내비게이션바 영역까지 덮기
                setFitInsetsTypes(0)
            }
        }
        windowManager.addView(view, params)
        inkView = view
        inkParams = params
    }

    /** 현재 모드(펜/통과)를 필기 창과 툴바에 반영합니다. */
    private fun applyMode() {
        val view = inkView ?: return
        val params = inkParams ?: return
        if (penMode) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            params.alpha = 1f
        } else {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            params.alpha = passThroughAlpha()
        }
        windowManager.updateViewLayout(view, params)

        modeButton.text = getString(if (penMode) R.string.tb_pen else R.string.tb_pass)
        setButtonActive(modeButton, penMode)
        eraserButton.isEnabled = penMode
        eraserButton.alpha = if (penMode) 1f else 0.4f
    }

    /**
     * Android 12(API 31)+ 에서는 다른 앱 창을 "통과"하는 터치가, 덮고 있는 창의 투명도가
     * 시스템 한도(보통 0.8)보다 높으면 차단됩니다. 그래서 한도 이하로 낮춥니다.
     */
    private fun passThroughAlpha(): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val im = getSystemService(Context.INPUT_SERVICE) as InputManager
            // 부동소수 오차로 한도를 살짝 넘지 않도록 약간 더 낮춥니다.
            return (im.maximumObscuringOpacityForTouch - 0.01f).coerceIn(0f, 1f)
        }
        return 1f
    }

    // ---------------------------------------------------------------- 툴바 창

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun makeButton(text: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            minWidth = dp(56)
            minHeight = dp(48)
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(200, 60, 60, 60))
            }
            setOnClickListener { onClick() }
        }

    private fun setButtonActive(button: TextView, active: Boolean) {
        (button.background as? GradientDrawable)?.setColor(
            if (active) Color.argb(230, 0x1E, 0x88, 0xE5) else Color.argb(200, 60, 60, 60)
        )
    }

    private fun spacer(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(6))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addToolbarWindow() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.argb(140, 0, 0, 0))
            }
        }

        // 이동 손잡이: 끌어서 툴바 위치를 옮깁니다.
        val handle = makeButton(getString(R.string.tb_move)) {}
        handle.textSize = 18f
        handle.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                val p = toolbarParams ?: return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = p.x
                        startY = p.y
                        touchX = e.rawX
                        touchY = e.rawY
                    }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = startX + (e.rawX - touchX).toInt()
                        p.y = startY + (e.rawY - touchY).toInt()
                        toolbar?.let { windowManager.updateViewLayout(it, p) }
                    }
                }
                return true
            }
        })

        modeButton = makeButton(getString(R.string.tb_pen)) {
            penMode = !penMode
            applyMode()
        }

        colorButton = makeButton(getString(R.string.tb_color)) {
            colorIndex = (colorIndex + 1) % PEN_COLORS.size
            inkView?.penColor = PEN_COLORS[colorIndex]
            inkView?.eraserMode = false
            setButtonActive(eraserButton, false)
            updateColorButton()
        }
        updateColorButton()

        eraserButton = makeButton(getString(R.string.tb_eraser)) {
            val v = inkView ?: return@makeButton
            v.eraserMode = !v.eraserMode
            setButtonActive(eraserButton, v.eraserMode)
        }

        val clearButton = makeButton(getString(R.string.tb_clear)) { inkView?.clearAll() }
        val closeButton = makeButton(getString(R.string.tb_close)) { stopSelf() }

        listOf(handle, modeButton, colorButton, eraserButton, clearButton, closeButton)
            .forEachIndexed { i, b ->
                if (i > 0) bar.addView(spacer())
                bar.addView(b)
            }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // 툴바 바깥의 터치는 아래 창으로 그대로 갑니다.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(120)
        }
        // 필기 창보다 나중에 추가해야 툴바가 위에 표시됩니다.
        windowManager.addView(bar, params)
        toolbar = bar
        toolbarParams = params
    }

    private fun updateColorButton() {
        // 색 버튼 배경을 현재 펜 색으로 칠해 지금 색을 보여 줍니다.
        (colorButton.background as? GradientDrawable)?.apply {
            setColor(PEN_COLORS[colorIndex])
            setStroke(dp(2), Color.WHITE)
        }
    }
}
