package tv.boughazi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Entrada animada de BH: luces, pelota que rebota, choque de la B y la H y bienvenida. */
class IntroView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    companion object {
        const val DURATION_MS = 6500L
    }

    private class Particle(val angle: Float, val speed: Float, val size: Float, val color: Int)

    private val red = Color.rgb(229, 9, 20)
    private val logo: Bitmap? = BitmapFactory.decodeResource(resources, R.drawable.app_logo)
    private val field: Bitmap? = BitmapFactory.decodeResource(resources, R.drawable.campo_futbol)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
    }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val path = Path()
    private val rect = RectF()
    private var startedAt = 0L

    private val particles: List<Particle> = Random(7).let { r ->
        val colors = intArrayOf(Color.WHITE, Color.rgb(255, 200, 60), red)
        List(90) {
            Particle(r.nextFloat() * 6.283f, 0.25f + r.nextFloat() * 0.9f, 2f + r.nextFloat() * 5f, colors[r.nextInt(3)])
        }
    }

    fun start() {
        startedAt = SystemClock.elapsedRealtime()
        invalidate()
    }

    private fun progress(t: Float, from: Float, to: Float) = max(0f, min(1f, (t - from) / (to - from)))

    private fun easeOut(p: Float) = 1f - (1f - p) * (1f - p) * (1f - p)

    private fun bounce(x: Float): Float {
        var p = x
        return when {
            p < 1f / 2.75f -> 7.5625f * p * p
            p < 2f / 2.75f -> { p -= 1.5f / 2.75f; 7.5625f * p * p + 0.75f }
            p < 2.5f / 2.75f -> { p -= 2.25f / 2.75f; 7.5625f * p * p + 0.9375f }
            else -> { p -= 2.625f / 2.75f; 7.5625f * p * p + 0.984375f }
        }
    }

    private fun alphaColor(color: Int, alpha: Float) =
        Color.argb((255 * max(0f, min(1f, alpha))).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        // +0,2 s para que el choque de las letras caiga en el golpe de la música.
        val t = elapsed / 1000f + 0.2f
        val cx = w / 2f
        val ballY = h * 0.27f

        canvas.drawColor(Color.rgb(4, 4, 14))

        // Temblor de pantalla justo después del choque.
        canvas.save()
        val shake = 1f - progress(t, 1.7f, 2.1f)
        if (t >= 1.7f && shake > 0f) {
            canvas.translate(h * 0.02f * shake * sin(t * 90f), h * 0.012f * shake * cos(t * 70f))
        }

        drawField(canvas, t, w, h)
        drawBeams(canvas, t, w, h)
        drawRings(canvas, t, cx, ballY, h)
        drawParticles(canvas, t, cx, h)
        drawBall(canvas, t, cx, ballY, h)
        drawLetters(canvas, t, cx, w, h)

        drawLine(canvas, "BIENVENIDOS A BH", t, 2.1f, cx, h * 0.735f, h * 0.075f, Color.WHITE, h)
        drawLine(canvas, "أهلاً وسهلاً بكم في BH", t, 2.5f, cx, h * 0.825f, h * 0.065f, Color.rgb(255, 200, 60), h)
        drawLine(canvas, "EL CANAL DE TODOS LOS CANALES DEL MUNDO", t, 2.9f, cx, h * 0.895f, h * 0.030f, Color.rgb(175, 180, 205), h)

        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(45, 45, 70)
        rect.set(w * 0.35f, h * 0.95f, w * 0.65f, h * 0.958f)
        canvas.drawRoundRect(rect, h * 0.004f, h * 0.004f, paint)
        paint.color = red
        rect.right = w * 0.35f + w * 0.30f * progress(elapsed.toFloat(), 0f, DURATION_MS.toFloat())
        canvas.drawRoundRect(rect, h * 0.004f, h * 0.004f, paint)
        canvas.restore()

        val flash = 1f - progress(t, 1.7f, 2.05f)
        if (t >= 1.7f && flash > 0f) {
            canvas.drawColor(alphaColor(Color.WHITE, 0.7f * flash * flash))
        }

        if (elapsed < DURATION_MS + 1000L && isShown) postInvalidateOnAnimation()
    }

    private fun drawField(canvas: Canvas, t: Float, w: Float, h: Float) {
        val bitmap = field ?: return
        val zoom = 1.18f - 0.18f * easeOut(progress(t, 0f, 4.5f))
        rect.set(w / 2f - w * zoom / 2f, h / 2f - h * zoom / 2f, w / 2f + w * zoom / 2f, h / 2f + h * zoom / 2f)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.alpha = (255 * 0.32f * progress(t, 0f, 0.8f)).toInt()
        canvas.drawBitmap(bitmap, null, rect, paint)
    }

    private fun drawBeams(canvas: Canvas, t: Float, w: Float, h: Float) {
        val colors = intArrayOf(red, Color.rgb(60, 120, 255))
        for (side in 0..1) {
            val x = w * side
            val swing = sin(t * 1.6f + side * 2f) * 0.18f
            val targetX = w * (0.5f + if (side == 0) swing else -swing)
            path.reset()
            path.moveTo(x, -20f)
            path.lineTo(targetX - w * 0.10f, h)
            path.lineTo(targetX + w * 0.10f, h)
            path.close()
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            paint.shader = LinearGradient(
                x, 0f, targetX, h,
                alphaColor(colors[side], 0.35f * progress(t, 0.2f, 1f)), alphaColor(colors[side], 0.05f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, paint)
        }
        paint.shader = null
    }

    private fun drawRings(canvas: Canvas, t: Float, cx: Float, cy: Float, h: Float) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        for (i in 0..2) {
            val p = progress(t, 1.0f + i * 0.18f, 2.1f + i * 0.18f)
            if (p > 0f && p < 1f) {
                paint.color = alphaColor(Color.WHITE, 0.67f * (1f - p))
                paint.strokeWidth = max(1f, h * 0.011f * (1f - p))
                canvas.drawCircle(cx, cy, h * (0.12f + 0.65f * easeOut(p)), paint)
            }
        }
        paint.style = Paint.Style.FILL
    }

    private fun drawParticles(canvas: Canvas, t: Float, cx: Float, h: Float) {
        val p = progress(t, 1.7f, 3.2f)
        if (p <= 0f || p >= 1f) return
        for (particle in particles) {
            val distance = h * particle.speed * easeOut(p)
            val x = cx + cos(particle.angle) * distance * 1.3f
            val y = h * 0.55f + sin(particle.angle) * distance * 0.8f + h * 0.15f * p * p
            paint.color = alphaColor(particle.color, 1f - p)
            canvas.drawCircle(x, y, particle.size * (h / 720f) * (1f - p), paint)
        }
    }

    private fun drawBall(canvas: Canvas, t: Float, cx: Float, restY: Float, h: Float) {
        val bitmap = logo ?: return
        val p = progress(t, 0.1f, 1.2f)
        if (p <= 0f) return
        val y = -h * 0.2f + (restY + h * 0.2f) * bounce(p)
        val half = h * 0.15f
        canvas.save()
        canvas.rotate(-t * 220f, cx, y)
        paint.color = Color.BLACK
        rect.set(cx - half, y - half, cx + half, y + half)
        canvas.drawBitmap(bitmap, null, rect, paint)
        canvas.restore()
    }

    private fun drawLetters(canvas: Canvas, t: Float, cx: Float, w: Float, h: Float) {
        val p = progress(t, 1.15f, 1.7f)
        if (p <= 0f) return
        val baseSize = h * 0.24f
        val pop = 1f + 0.18f * sin(PI.toFloat() * progress(t, 1.7f, 2.0f))
        val y = h * 0.56f + baseSize * 0.36f
        val bx = cx - h * 0.085f - w * 0.65f * (1f - p * p)
        val hx = cx + h * 0.095f + w * 0.65f * (1f - p * p)

        // Estela mientras vienen corriendo.
        if (p < 1f) {
            letters.textSize = baseSize
            letters.clearShadowLayer()
            for (k in 3 downTo 1) {
                letters.color = alphaColor(Color.WHITE, 0.16f)
                canvas.drawText("B", bx - k * h * 0.075f, y, letters)
                letters.color = alphaColor(red, 0.16f)
                canvas.drawText("H", hx + k * h * 0.075f, y, letters)
            }
        }

        letters.textSize = baseSize * pop
        letters.color = Color.WHITE
        letters.setShadowLayer(h * 0.03f, 0f, 0f, red)
        canvas.drawText("B", bx, y, letters)
        letters.color = red
        letters.setShadowLayer(h * 0.03f, 0f, 0f, Color.WHITE)
        canvas.drawText("H", hx, y, letters)
        letters.clearShadowLayer()

        // Brillo dorado que recorre las letras.
        val shine = progress(t, 2.0f, 2.7f)
        if (shine > 0f && shine < 1f) {
            val x = cx - h * 0.35f + h * 0.7f * shine
            val gold = Color.rgb(255, 235, 150)
            letters.textSize = baseSize
            letters.color = Color.WHITE
            letters.shader = LinearGradient(
                x - h * 0.08f, 0f, x + h * 0.08f, h * 0.04f,
                intArrayOf(alphaColor(gold, 0f), gold, alphaColor(gold, 0f)), null, Shader.TileMode.CLAMP
            )
            canvas.drawText("B", bx, y, letters)
            canvas.drawText("H", hx, y, letters)
            letters.shader = null
        }
    }

    private fun drawLine(
        canvas: Canvas, text: String, t: Float, from: Float,
        x: Float, y: Float, size: Float, color: Int, h: Float
    ) {
        val p = easeOut(progress(t, from, from + 0.55f))
        if (p <= 0f) return
        words.textSize = size
        words.color = alphaColor(color, p)
        canvas.drawText(text, x, y + size * 0.35f + h * 0.05f * (1f - p), words)
    }
}
