package tv.boughazi.app

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Pantalla de una sección (Inicio, En vivo, Películas, Series): un destacado
 * arriba y filas de tarjetas debajo. Lo que aún no tiene contenido se ve
 * como "Próximamente"; para llenarlo basta con pasarle tarjetas reales.
 */
class SectionPage(private val context: Context, private val container: FrameLayout) {

    class Card(
        val title: String,
        val subtitle: String = "",
        val loadImage: ((ImageView) -> Unit)? = null,
        /** Cartel alto (películas y series) en vez de tarjeta pequeña. */
        val poster: Boolean = false,
        val onClick: () -> Unit
    )

    class Row(val title: String, val cards: List<Card>)

    private val density = context.resources.displayMetrics.density
    private var firstFocus: View? = null

    private fun dp(value: Int) = (value * density).toInt()

    fun show(
        label: String,
        title: String,
        body: String,
        button: String,
        onButton: () -> Unit,
        rows: List<Row>,
        overVideo: Boolean = false,
        second: Pair<String, () -> Unit>? = null,
        art: ((ImageView) -> Unit)? = null
    ) {
        container.removeAllViews()
        firstFocus = null

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, dp(24))
        }
        val top = hero(label, title, body, button, onButton, overVideo, second)
        if (art == null) {
            column.addView(top)
        } else {
            // Destacado con su cartel a la derecha.
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            line.addView(top, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                .apply { marginStart = dp(24) })
            val cover = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            art(cover)
            line.addView(cover, LinearLayout.LayoutParams(dp(130), dp(195))
                .apply { marginStart = dp(12); marginEnd = dp(24) })
            column.addView(line)
        }
        rows.filter { it.cards.isNotEmpty() }.forEach { row ->
            column.addView(text(row.title, 18f, 0xFFFFFFFF.toInt(), true).apply {
                setPadding(dp(24), dp(16), dp(24), dp(6))
            })
            column.addView(cardRow(row.cards))
        }

        val scroll = ScrollView(context)
        scroll.isFocusable = false
        scroll.addView(column)
        container.addView(
            scroll,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    fun requestFocus() {
        firstFocus?.requestFocus()
    }

    private fun hero(
        label: String,
        title: String,
        body: String,
        button: String,
        onButton: () -> Unit,
        overVideo: Boolean,
        second: Pair<String, () -> Unit>?
    ): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            // Sobre el vídeo no lleva fondo, para que se vea el canal.
            if (!overVideo) background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF1D2F6B.toInt(), 0xFF101030.toInt(), 0xFF3A1024.toInt())
            ).apply { cornerRadius = dp(16).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(24), 0, dp(24), 0) }
        }
        box.addView(text(label, 12f, 0xFF8FB4FF.toInt(), true))
        box.addView(text(title, 28f, 0xFFFFFFFF.toInt(), true))
        box.addView(text(body, 14f, 0xFFC9CCE0.toInt(), false))

        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun add(value: String, color: Int, click: () -> Unit): View {
            val view = text(value, 15f, 0xFFFFFFFF.toInt(), true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(22), dp(10), dp(22), dp(10))
                isFocusable = true
                isClickable = true
                setOnClickListener { click() }
            }
            paint(view, color, 24)
            buttons.addView(view, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(12) })
            return view
        }
        firstFocus = add(button, 0xFF1FA8E0.toInt(), onButton)
        second?.let { add(it.first, 0x55FFFFFF, it.second) }
        box.addView(buttons, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })
        return box
    }

    private fun cardRow(cards: List<Card>): View {
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(18), dp(4), dp(18), dp(4))
        }
        cards.forEach { card -> line.addView(cardView(card)) }
        return HorizontalScrollView(context).apply {
            isFocusable = false
            isHorizontalScrollBarEnabled = false
            addView(line)
        }
    }

    private fun posterView(card: Card): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(5), dp(5), dp(5))
            isFocusable = true
            isClickable = true
            setOnClickListener { card.onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(122), ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(4), dp(2), dp(4), dp(2)) }
        }
        // Hueco con degradado mientras no haya cartel.
        val frame = FrameLayout(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF2A2F63.toInt(), 0xFF14152E.toInt(), 0xFF3A1430.toInt())
            ).apply { cornerRadius = dp(8).toFloat() }
        }
        if (card.loadImage == null) {
            val ball = ImageView(context).apply {
                setImageResource(R.drawable.app_logo)
                alpha = 0.35f
            }
            frame.addView(ball, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        } else {
            val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            frame.addView(image, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            card.loadImage.invoke(image)
        }
        box.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(168)))
        box.addView(text(card.title, 13f, 0xFFFFFFFF.toInt(), true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(2), dp(5), 0, 0)
        })
        box.addView(text(card.subtitle, 11f, 0xFF9DA3C0.toInt(), false).apply {
            maxLines = 1
            setPadding(dp(2), 0, 0, 0)
        })
        paint(box, 0x00000000, 10)
        return box
    }

    private fun cardView(card: Card): View {
        if (card.poster) return posterView(card)
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isFocusable = true
            isClickable = true
            setOnClickListener { card.onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(150), dp(104))
                .apply { setMargins(dp(6), dp(2), dp(6), dp(2)) }
        }
        card.loadImage?.let { load ->
            val image = ImageView(context)
            box.addView(image, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)))
            load(image)
        }
        box.addView(text(card.title, 13f, 0xFFFFFFFF.toInt(), true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        })
        if (card.subtitle.isNotEmpty()) {
            box.addView(text(card.subtitle, 11f, 0xFF9DA3C0.toInt(), false).apply { gravity = Gravity.CENTER })
        }
        paint(box, 0xFF1B1D3A.toInt(), 12)
        return box
    }

    /** Fondo redondeado que marca con borde blanco lo que tiene el foco del mando. */
    private fun paint(view: View, color: Int, radius: Int) {
        fun shape(focused: Boolean) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (focused) setStroke(dp(3), 0xFFFFFFFF.toInt())
        }
        view.background = shape(false)
        view.setOnFocusChangeListener { v, focused -> v.background = shape(focused) }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
    }
}
