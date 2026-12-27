package tv.boughazi.app

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/** Entrada sencilla: solo el logo (la pelota) girando, sin texto ni sonido. */
class IntroView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    companion object {
        const val DURATION_MS = 2500L
    }

    private val logo = BitmapFactory.decodeResource(resources, R.drawable.app_logo)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private var startedAt = 0L

    fun start() {
        startedAt = SystemClock.elapsedRealtime()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF0B0B1C.toInt())
        val time = (SystemClock.elapsedRealtime() - startedAt) / 1000f

        // Aparece creciendo y luego "respira" suavemente mientras gira.
        val appear = (time / 0.6f).coerceIn(0f, 1f)
        val grow = 1f - (1f - appear) * (1f - appear)
        val pulse = 1f + 0.04f * kotlin.math.sin(time * 4f)
        val half = height * 0.17f * (0.5f + 0.5f * grow) * pulse
        val x = width / 2f
        val y = height / 2f

        paint.alpha = (255 * grow).toInt()
        box.set(x - half, y - half, x + half, y + half)
        canvas.save()
        canvas.rotate(time * 150f, x, y)
        canvas.drawBitmap(logo, null, box, paint)
        canvas.restore()

        if (isShown) postInvalidateOnAnimation()
    }
}
