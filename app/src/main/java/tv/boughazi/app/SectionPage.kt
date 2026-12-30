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
import android.widget.TextClock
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
        /** Puesto en una fila numerada (1, 2, 3…); 0 = sin número. */
        val rank: Int = 0,
        val onClick: () -> Unit
    )

    class Row(val title: String, val cards: List<Card>)

    /** Una portada del carrusel grande de Películas o Series. */
    class Slide(
        val label: String,
        val title: String,
        val meta: String,
        val body: String,
        val loadImage: ((ImageView) -> Unit)? = null,
        val onPlay: () -> Unit,
        val onInfo: () -> Unit
    )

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
        art: ((ImageView) -> Unit)? = null,
        /** Barra de arriba (Buscar, Películas, Series); la elegida va resaltada. */
        tabs: List<Pair<String, () -> Unit>> = emptyList(),
        selectedTab: Int = -1,
        slides: List<Slide> = emptyList()
    ) {
        container.removeAllViews()
        firstFocus = null

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, dp(24))
        }
        if (tabs.isNotEmpty()) column.addView(tabBar(tabs, selectedTab))
        val top = if (slides.isEmpty()) hero(label, title, body, button, onButton, overVideo, second) else null
        if (top == null) {
            column.addView(banner(slides))
        } else if (art == null) {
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

    private fun tabBar(tabs: List<Pair<String, () -> Unit>>, selected: Int): View {
        val bar = FrameLayout(context)
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                setColor(0xCC1B1D3A.toInt())
                cornerRadius = dp(22).toFloat()
            }
        }
        tabs.forEachIndexed { index, tab ->
            val item = text(tab.first, 13f, 0xFFFFFFFF.toInt(), true).apply {
                setPadding(dp(16), dp(7), dp(16), dp(7))
                isFocusable = true
                isClickable = true
                setOnClickListener { tab.second() }
            }
            paint(item, if (index == selected) 0x44FFFFFF else 0x00000000, 18)
            pill.addView(item)
        }
        bar.addView(pill, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL
        ))
        val clock = TextClock(context).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
        }
        bar.addView(clock, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL
        ).apply { marginEnd = dp(24) })
        return bar
    }

    /** Portada grande que va pasando sola, con sus puntos. */
    private fun banner(slides: List<Slide>): View {
        val frame = FrameLayout(context)
        val background = 0xFF0B0B1C.toInt()

        // El cartel ocupa la derecha y se funde con el fondo.
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val split = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        split.addView(View(context), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 4f))
        split.addView(image, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 6f))
        frame.addView(split, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250)))
        frame.addView(View(context).apply {
            this.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(background, background, 0x000B0B1C)
            )
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250)))

        val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), 0, 0)
        }
        val label = text("", 11f, 0xFF8FB4FF.toInt(), true)
        val title = text("", 28f, 0xFFFFFFFF.toInt(), true).apply { maxLines = 2 }
        val meta = text("", 12f, 0xFFC9CCE0.toInt(), true)
        val body = text("", 13f, 0xFFC9CCE0.toInt(), false).apply { maxLines = 3 }
        listOf(label, title, meta, body).forEach { info.addView(it) }

        var current = 0
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(value: String, color: Int, click: () -> Unit): View {
            val view = text(value, 13f, 0xFFFFFFFF.toInt(), true).apply {
                setPadding(dp(18), dp(8), dp(18), dp(8))
                isFocusable = true
                isClickable = true
                setOnClickListener { click() }
            }
            paint(view, color, 8)
            buttons.addView(view, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(10) })
            return view
        }
        val play = button("▶  Ver ahora", 0xFF1FA8E0.toInt()) { slides[current].onPlay() }
        val more = button("Más información", 0x55FFFFFF) { slides[current].onInfo() }
        firstFocus = play
        info.addView(buttons, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        val dots = text("", 10f, 0xFFFFFFFF.toInt(), false).apply { setPadding(0, dp(10), 0, 0) }
        info.addView(dots)
        val width = (context.resources.displayMetrics.widthPixels * 0.5f).toInt()
        frame.addView(info, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun bind() {
            val slide = slides[current]
            label.text = slide.label
            title.text = slide.title
            meta.text = slide.meta
            body.text = slide.body
            if (slide.loadImage == null) image.setImageDrawable(null) else slide.loadImage.invoke(image)
            dots.text = if (slides.size < 2) "" else
                slides.indices.joinToString("  ") { if (it == current) "▬" else "•" }
        }
        bind()

        if (slides.size > 1) {
            frame.postDelayed(object : Runnable {
                override fun run() {
                    // Si la pantalla ya se cerró, se deja de pasar.
                    if (!frame.isAttachedToWindow) return
                    // Con un botón elegido no cambia, para no abrir otra cosa.
                    if (!play.isFocused && !more.isFocused) {
                        current = (current + 1) % slides.size
                        bind()
                    }
                    frame.postDelayed(this, 7000L)
                }
            }, 7000L)
        }
        return frame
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
        // El cartel elegido crece un poco.
        val highlight = box.onFocusChangeListener
        box.setOnFocusChangeListener { view, focused ->
            highlight.onFocusChange(view, focused)
            val scale = if (focused) 1.06f else 1f
            view.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
        }
        if (card.rank == 0) return box

        // Fila numerada: el puesto en grande junto al cartel.
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
        }
        line.addView(text(card.rank.toString(), 72f, 0x99FFFFFF.toInt(), true).apply {
            includeFontPadding = false
            setPadding(dp(6), 0, 0, dp(34))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM })
        line.addView(box)
        return line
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
