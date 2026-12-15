package com.example.mockwalker

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

class JoystickOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var joystickView: View? = null
    private var baseSpeedMps = 1.4

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_OVERLAY) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.hasExtra(MockLocationService.EXTRA_SPEED_MPS) == true) {
            baseSpeedMps = intent.getDoubleExtra(MockLocationService.EXTRA_SPEED_MPS, baseSpeedMps)
        }
        if (joystickView == null) {
            showJoystick()
        }
        return START_STICKY
    }

    private fun showJoystick() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm
        val sizePx = 320

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = 48
            y = 180
        }

        val view = object : View(this) {
            private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#88222222")
                style = Paint.Style.FILL
            }
            private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CCFFFFFF")
                style = Paint.Style.STROKE
                strokeWidth = 4f
            }
            private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#DD4CAF50")
                style = Paint.Style.FILL
            }

            private var knobX = sizePx / 2f
            private var knobY = sizePx / 2f
            private val knobRadius = sizePx * 0.14f

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                knobX = w / 2f
                knobY = h / 2f
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val cx = width / 2f
                val cy = height / 2f
                val r = min(width, height) * 0.36f
                canvas.drawCircle(cx, cy, r, basePaint)
                canvas.drawCircle(cx, cy, r, borderPaint)
                canvas.drawCircle(knobX, knobY, knobRadius, knobPaint)
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                val cx = width / 2f
                val cy = height / 2f
                val r = min(width, height) * 0.36f

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        val dx = event.x - cx
                        val dy = event.y - cy
                        val dist = hypot(dx, dy)
                        val clampedDist = min(dist, r)
                        val angleRad = atan2(dy, dx).toDouble()

                        knobX = cx + (clampedDist * cos(angleRad)).toFloat()
                        knobY = cy + (clampedDist * sin(angleRad)).toFloat()
                        invalidate()

                        val mathDeg = Math.toDegrees(angleRad)
                        val compassBearing = ((mathDeg + 90.0) + 360.0) % 360.0
                        val ratio = (clampedDist / r).coerceIn(0f, 1f).toDouble()
                        val targetSpeed = baseSpeedMps * ratio

                        try {
                            startService(
                                Intent(this@JoystickOverlayService, MockLocationService::class.java).apply {
                                    action = MockLocationService.ACTION_UPDATE
                                    putExtra(MockLocationService.EXTRA_BEARING, compassBearing)
                                    putExtra(MockLocationService.EXTRA_SPEED_MPS, targetSpeed)
                                }
                            )
                        } catch (_: Exception) {
                        }
                        return true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        knobX = cx
                        knobY = cy
                        invalidate()
                        try {
                            startService(
                                Intent(this@JoystickOverlayService, MockLocationService::class.java).apply {
                                    action = MockLocationService.ACTION_UPDATE
                                    putExtra(MockLocationService.EXTRA_SPEED_MPS, 0.0)
                                }
                            )
                        } catch (_: Exception) {
                        }
                        return true
                    }
                }
                return super.onTouchEvent(event)
            }
        }

        try {
            wm.addView(view, params)
            joystickView = view
        } catch (_: Exception) {
            joystickView = null
        }
    }

    override fun onDestroy() {
        joystickView?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {
            }
            joystickView = null
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP_OVERLAY = "ACTION_STOP_OVERLAY"
    }
}
