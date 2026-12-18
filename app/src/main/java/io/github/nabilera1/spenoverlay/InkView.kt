package io.github.nabilera1.spenoverlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.view.MotionEvent
import android.view.View

/**
 * 투명한 전체 화면 필기 레이어.
 *
 * - S Pen, 손가락, 마우스 모두로 그립니다. 한 번에 한 획만 그립니다.
 * - 손바닥 대책: 손가락(손바닥) 획이 그려지는 중에 S Pen 이 닿으면 그 획을 취소하고
 *   펜 획으로 바꿉니다. 시스템이 "손바닥이었다"고 알려 준 터치(FLAG_CANCELED)도 버립니다.
 * - 지우개로 동작하는 경우: 툴바 지우개 버튼, S Pen 뒤쪽 지우개(TOOL_TYPE_ERASER),
 *   S Pen 옆 버튼, 마우스 오른쪽 버튼 (기기가 해당 정보를 보내 줄 때만).
 * - 지우개는 "획 지우개": 펜이 닿은 획 전체를 지웁니다.
 * - 저장 기능은 없습니다. 앱을 닫으면 모두 사라집니다.
 */
class InkView(context: Context) : View(context) {

    /** 한 획: 좌표 목록(x0,y0,x1,y1...)과 색/굵기. */
    private class Stroke(val color: Int, val width: Float) {
        val points = ArrayList<Float>()
        val path = Path()

        fun add(x: Float, y: Float) {
            val n = points.size
            if (n == 0) {
                path.moveTo(x, y)
            } else {
                // 이전 점과 현재 점의 중간까지 곡선으로 이어서 매끄럽게 그립니다.
                val px = points[n - 2]
                val py = points[n - 1]
                path.quadTo(px, py, (px + x) / 2f, (py + y) / 2f)
            }
            points.add(x)
            points.add(y)
        }

        fun finish() {
            val n = points.size
            if (n >= 2) {
                path.lineTo(points[n - 2], points[n - 1])
            }
        }
    }

    private val density = resources.displayMetrics.density

    private val strokes = ArrayList<Stroke>()
    private var current: Stroke? = null

    /** 지금 펜을 대고 있는 포인터 id (없으면 -1). */
    private var activePointerId = -1
    /** 지금 획을 그리는 도구가 S Pen 인지 (손바닥 판단용). */
    private var activeIsPen = false
    private var erasingThisGesture = false
    private var eraserX = 0f
    private var eraserY = 0f

    /** 툴바의 "지우개" 버튼으로 켜는 지우개 모드. */
    var eraserMode = false

    var penColor: Int = Color.rgb(0xE5, 0x39, 0x35)
    var penWidthPx: Float = 3f * density
    private val eraserRadiusPx = 16f * density

    /** 끝난 획들을 미리 그려 두는 비트맵 (매번 모든 획을 다시 그리지 않기 위함). */
    private var cache: Bitmap? = null
    private var cacheCanvas: Canvas? = null

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** 점 하나만 찍었을 때(탭) 보이도록 쓰는 붓. */
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val eraserCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(200, 90, 90, 90)
    }

    // ---------------------------------------------------------------- 그리기

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cache?.recycle()
        cache = null
        cacheCanvas = null
        if (w > 0 && h > 0) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            cache = bmp
            cacheCanvas = Canvas(bmp)
            redrawCache()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cache?.recycle()
        cache = null
        cacheCanvas = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        cache?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        current?.let { drawStroke(canvas, it) }
        if (erasingThisGesture && activePointerId != -1) {
            canvas.drawCircle(eraserX, eraserY, eraserRadiusPx, eraserCursorPaint)
        }
    }

    private fun drawStroke(canvas: Canvas, s: Stroke) {
        if (s.points.size == 2) {
            dotPaint.color = s.color
            canvas.drawCircle(s.points[0], s.points[1], s.width / 2f, dotPaint)
        } else {
            strokePaint.color = s.color
            strokePaint.strokeWidth = s.width
            canvas.drawPath(s.path, strokePaint)
        }
    }

    private fun redrawCache() {
        val c = cacheCanvas ?: return
        cache?.eraseColor(Color.TRANSPARENT)
        for (s in strokes) drawStroke(c, s)
    }

    /** 모든 필기를 지웁니다. */
    fun clearAll() {
        strokes.clear()
        current = null
        activePointerId = -1
        erasingThisGesture = false
        cache?.eraseColor(Color.TRANSPARENT)
        invalidate()
    }

    // ---------------------------------------------------------------- 입력

    private fun isPen(event: MotionEvent, index: Int): Boolean {
        val t = event.getToolType(index)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    private fun wantsErase(event: MotionEvent, index: Int): Boolean {
        if (eraserMode) return true
        val tool = event.getToolType(index)
        if (tool == MotionEvent.TOOL_TYPE_ERASER) return true
        val buttons = event.buttonState
        // S Pen 옆 버튼. 기기/설정에 따라 전달되지 않을 수도 있습니다.
        if (tool == MotionEvent.TOOL_TYPE_STYLUS &&
            (buttons and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        ) return true
        // 마우스 오른쪽 버튼
        return tool == MotionEvent.TOOL_TYPE_MOUSE &&
            (buttons and MotionEvent.BUTTON_SECONDARY) != 0
    }

    /** Android 13+ 에서 시스템이 이 터치를 "손바닥 등 실수"로 판단해 취소했는지. */
    private fun wasCanceledBySystem(event: MotionEvent): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (event.flags and MotionEvent.FLAG_CANCELED) != 0

    private fun startGesture(event: MotionEvent, index: Int) {
        activePointerId = event.getPointerId(index)
        activeIsPen = isPen(event, index)
        // 입력을 묶지 않고 바로바로 받아 지연을 줄입니다.
        requestUnbufferedDispatch(event)
        val x = event.getX(index)
        val y = event.getY(index)
        erasingThisGesture = wantsErase(event, index)
        if (erasingThisGesture) {
            eraseAt(x, y)
        } else {
            current = Stroke(penColor, penWidthPx).also { it.add(x, y) }
        }
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                if (activePointerId == -1) {
                    // 아무것도 그리고 있지 않으면: 어떤 도구든 새 획 시작
                    startGesture(event, index)
                } else if (!activeIsPen && isPen(event, index)) {
                    // 손가락 획 도중 S Pen 이 닿음 → 손가락 쪽은 손바닥으로 보고 취소
                    finishGesture(commit = false)
                    startGesture(event, index)
                }
                // 그 밖의 경우(이미 그리는 중에 다른 손가락이 닿음)는 무시
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val index = event.findPointerIndex(activePointerId)
                    if (index >= 0) {
                        // 이전 이벤트 이후 쌓인 중간 점들까지 모두 사용해 선이 끊기지 않게 합니다.
                        for (h in 0 until event.historySize) {
                            handleMove(event.getHistoricalX(index, h), event.getHistoricalY(index, h))
                        }
                        handleMove(event.getX(index), event.getY(index))
                        invalidate()
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                if (activePointerId != -1 && event.getPointerId(index) == activePointerId) {
                    finishGesture(commit = !wasCanceledBySystem(event))
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (activePointerId != -1) finishGesture(commit = false)
            }
        }
        // 펜 모드에서는 이 창이 모든 터치를 받습니다.
        return true
    }

    private fun handleMove(x: Float, y: Float) {
        if (erasingThisGesture) {
            eraseAt(x, y)
        } else {
            current?.add(x, y)
        }
    }

    private fun finishGesture(commit: Boolean) {
        val s = current
        if (s != null && commit) {
            s.finish()
            strokes.add(s)
            cacheCanvas?.let { drawStroke(it, s) }
        }
        current = null
        activePointerId = -1
        activeIsPen = false
        erasingThisGesture = false
        invalidate()
    }

    /** (x, y) 근처를 지나는 획을 통째로 지웁니다. */
    private fun eraseAt(x: Float, y: Float) {
        eraserX = x
        eraserY = y
        val removed = strokes.removeAll { hits(it, x, y) }
        if (removed) redrawCache()
    }

    private fun hits(s: Stroke, x: Float, y: Float): Boolean {
        val r = eraserRadiusPx + s.width / 2f
        val r2 = r * r
        val p = s.points
        if (p.size == 2) return dist2(x, y, p[0], p[1]) <= r2
        var i = 0
        while (i + 3 < p.size) {
            if (segDist2(x, y, p[i], p[i + 1], p[i + 2], p[i + 3]) <= r2) return true
            i += 2
        }
        return false
    }

    private fun dist2(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = ax - bx
        val dy = ay - by
        return dx * dx + dy * dy
    }

    /** 점 (px,py) 와 선분 (ax,ay)-(bx,by) 사이 거리의 제곱. */
    private fun segDist2(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 == 0f) return dist2(px, py, ax, ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return dist2(px, py, ax + t * dx, ay + t * dy)
    }
}
