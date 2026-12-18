package io.github.nabilera1.spenoverlay

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 시작 화면.
 * 1) "다른 앱 위에 표시" 권한을 받고
 * 2) 필기 도구(OverlayService)를 띄우거나 닫습니다.
 */
class MainActivity : Activity() {

    private lateinit var permStatus: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }

        fun title(textRes: Int) = TextView(this).apply {
            setText(textRes)
            textSize = 20f
            setTextColor(Color.BLACK)
            setPadding(0, dp(24), 0, dp(8))
        }

        content.addView(TextView(this).apply {
            setText(R.string.app_name)
            textSize = 28f
            setTextColor(Color.BLACK)
        })
        content.addView(TextView(this).apply {
            setText(R.string.intro)
            textSize = 16f
            setPadding(0, dp(12), 0, 0)
        })

        content.addView(title(R.string.step1_title))
        permStatus = TextView(this).apply { textSize = 16f }
        content.addView(permStatus)
        content.addView(Button(this).apply {
            setText(R.string.btn_grant)
            setOnClickListener { openOverlaySettings() }
        })

        content.addView(title(R.string.step2_title))
        startButton = Button(this).apply {
            setText(R.string.btn_start)
            setOnClickListener { startOverlay() }
        }
        stopButton = Button(this).apply {
            setText(R.string.btn_stop)
            setOnClickListener {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
                // 서비스가 완전히 멈춘 뒤 화면을 갱신
                it.postDelayed({ refreshUi() }, 300)
            }
        }
        content.addView(startButton)
        content.addView(stopButton)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(content)
        }

        // Android 15+ 는 앱 화면이 상태바/내비게이션바 뒤까지 그려지므로 그만큼 여백을 줍니다.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                )
            }
            insets
        }

        setContentView(scroll)

        // Android 13+ 알림 권한 요청 (거부해도 필기 기능은 동작합니다)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }

    override fun onResume() {
        super.onResume()
        // 설정 화면에서 돌아왔을 때 권한 상태를 다시 확인합니다.
        refreshUi()
    }

    private fun refreshUi() {
        val granted = Settings.canDrawOverlays(this)
        permStatus.setText(if (granted) R.string.perm_granted else R.string.perm_needed)
        val running = OverlayService.isRunning
        startButton.isEnabled = !running
        stopButton.visibility = if (running) View.VISIBLE else View.GONE
        permStatus.gravity = Gravity.START
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // 일부 기기에서 앱 지정 화면이 없으면 전체 목록 화면을 엽니다.
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun startOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.toast_need_perm, Toast.LENGTH_LONG).show()
            openOverlaySettings()
            return
        }
        startForegroundService(Intent(this, OverlayService::class.java))
        startButton.postDelayed({ refreshUi() }, 300)
        // 홈 화면으로 나가서 바로 다른 앱 위에 쓸 수 있게 합니다.
        moveTaskToBack(true)
    }
}
