package tv.boughazi.app

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope

/** Ficha de una película: cartel, datos, descripción y el botón para verla. */
object MovieDetail {

    fun show(activity: AppCompatActivity, movie: Movie, started: Boolean, onPlay: () -> Unit) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)

        fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF0B0B1C.toInt())
            setPadding(dp(40), dp(24), dp(40), dp(24))
        }
        val poster = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFF1B1D3A.toInt())
        }
        ImageLoader.load(activity.lifecycleScope, movie.posterUrl, poster)
        root.addView(poster, LinearLayout.LayoutParams(dp(170), dp(255)))

        val info = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        info.addView(text(movie.title, 28f, 0xFFFFFFFF.toInt(), true))
        val facts = listOfNotNull(movie.year?.toString(), movie.category.ifBlank { null })
        info.addView(text(facts.joinToString("  ·  "), 13f, 0xFF8FB4FF.toInt(), true))
        info.addView(text(movie.description, 14f, 0xFFC9CCE0.toInt(), false).apply {
            maxLines = 6
            setPadding(0, dp(10), 0, 0)
        })

        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, color: Int, action: () -> Unit): View {
            fun shape(focused: Boolean) = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(24).toFloat()
                if (focused) setStroke(dp(3), 0xFFFFFFFF.toInt())
            }
            val view = text(label, 15f, 0xFFFFFFFF.toInt(), true).apply {
                setPadding(dp(24), dp(11), dp(24), dp(11))
                isFocusable = true
                isClickable = true
                background = shape(false)
                setOnFocusChangeListener { v, focused -> v.background = shape(focused) }
                setOnClickListener { action() }
            }
            buttons.addView(view, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(12) })
            return view
        }
        val play = button(if (started) "▶  Seguir viendo" else "▶  Ver", 0xFF1FA8E0.toInt()) {
            dialog.dismiss()
            onPlay()
        }
        button("Volver", 0x55FFFFFF) { dialog.dismiss() }
        info.addView(buttons, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) })

        root.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { marginStart = dp(28) })

        dialog.setContentView(root)
        dialog.show()
        play.post { play.requestFocus() }
    }
}
