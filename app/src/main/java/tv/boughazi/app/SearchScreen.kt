package tv.boughazi.app

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import java.text.Normalizer

/**
 * Buscador a pantalla completa: teclado propio a la izquierda y los
 * resultados a la derecha, que cambian con cada letra. Funciona con el
 * mando y con el dedo.
 */
class SearchScreen(
    private val activity: AppCompatActivity,
    private val channels: List<Channel>,
    private val suggestions: List<Channel>,
    private val isWatching: (Channel) -> Boolean,
    private val isFavorite: (Channel) -> Boolean,
    private val onPick: (Channel) -> Unit
) {
    private val density = activity.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    // Los nombres se preparan una vez: sin mayúsculas ni acentos.
    private val index by lazy { channels.map { it to simplify(it.name) }.toMutableList() }

    private var query = ""
    private var arabic = false

    private lateinit var dialog: Dialog
    private lateinit var bar: TextView
    private lateinit var heading: TextView
    private lateinit var results: RecyclerView
    private lateinit var keyboard: LinearLayout
    private var cell = 0

    fun show() {
        dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)

        val screenHeight = activity.resources.displayMetrics.heightPixels / density
        cell = dp(((screenHeight - 140) / 7).toInt().coerceIn(28, 40))

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0B1C.toInt())
            setPadding(dp(24), dp(14), dp(24), dp(10))
        }

        bar = text("", 17f, 0xFFFFFFFF.toInt(), false).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            background = shape(0xFF23264A.toInt(), false)
        }
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))

        val body = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = dp(12) })

        keyboard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = shape(0xFF1B1D3A.toInt(), false)
        }
        body.addView(keyboard, LinearLayout.LayoutParams(
            cell * COLUMNS + dp(16), ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val right = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        heading = text("", 13f, 0xFF8FB4FF.toInt(), true)
        right.addView(heading)
        results = RecyclerView(activity).apply { layoutManager = LinearLayoutManager(activity) }
        right.addView(results, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { topMargin = dp(6) })
        body.addView(right, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
        ).apply { marginStart = dp(18) })

        buildKeyboard()
        update()

        dialog.setContentView(root)
        // Los números del mando, o un teclado de verdad, también escriben.
        dialog.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val typed = event.unicodeChar.toChar()
            when {
                code == KeyEvent.KEYCODE_DEL -> { delete(); true }
                typed.isLetterOrDigit() -> { type(typed.toString()); true }
                else -> false
            }
        }
        dialog.show()
        keyboard.post { focusFirstKey() }

        // Las películas se piden aparte y se suman en cuanto llegan.
        activity.lifecycleScope.launch {
            val movies = MovieRepository.fetchAll().orEmpty()
            if (movies.isEmpty() || !dialog.isShowing) return@launch
            movies.forEach { movie ->
                val entry = Channel(
                    MOVIE_PREFIX + movie.id, null, movie.title, "Película", movie.posterUrl, movie.videoUrl
                )
                index.add(entry to simplify(movie.title))
            }
            if (query.isNotEmpty()) update()
        }
    }

    private fun focusFirstKey() {
        ((keyboard.getChildAt(0) as? ViewGroup)?.getChildAt(0))?.requestFocus()
    }

    private fun buildKeyboard() {
        keyboard.removeAllViews()
        val letters = if (arabic) ARABIC else LATIN
        letters.chunked(COLUMNS).forEach { line ->
            val row = newRow()
            line.forEach { letter -> row.addView(key(letter.toString(), 1) { type(letter.toString()) }) }
        }
        val actions = newRow()
        actions.addView(key(if (arabic) "abc" else "عربي", 2) {
            arabic = !arabic
            buildKeyboard()
            keyboard.post { focusFirstKey() }
        })
        actions.addView(key("Espacio", 3) { type(" ") })
        actions.addView(key("Borrar", 2) { delete() })
    }

    private fun newRow(): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = if (arabic) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        keyboard.addView(row)
        return row
    }

    private fun key(label: String, width: Int, action: () -> Unit): View =
        text(label, if (width == 1) 16f else 13f, 0xFFFFFFFF.toInt(), true).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            background = shape(0x00000000, false)
            setOnClickListener { action() }
            setOnFocusChangeListener { v, focused -> v.background = shape(0x00000000, focused) }
            layoutParams = LinearLayout.LayoutParams(cell * width, cell)
        }

    private fun type(value: String) {
        if (query.length >= 40) return
        query += value
        update()
    }

    private fun delete() {
        query = query.dropLast(1)
        update()
    }

    private fun update() {
        bar.text = if (query.isEmpty()) "🔍  Canal, película o directo" else "🔍  $query"
        val wanted = simplify(query).trim()
        val found = if (wanted.isEmpty()) {
            suggestions.take(MAX_RESULTS)
        } else {
            // Primero los que empiezan por lo escrito.
            index.filter { it.second.contains(wanted) }
                .sortedBy { if (it.second.startsWith(wanted)) 0 else 1 }
                .take(MAX_RESULTS)
                .map { it.first }
        }
        heading.text = when {
            wanted.isEmpty() -> "● AHORA"
            found.isEmpty() -> "No hay resultados"
            else -> "RESULTADOS"
        }
        results.adapter = ChannelAdapter(
            activity.lifecycleScope,
            found,
            title = { _, channel -> channel.name },
            onLongSelect = { },
            isWatching = isWatching,
            isFavorite = isFavorite
        ) { position ->
            dialog.dismiss()
            onPick(found[position])
        }
    }

    private fun simplify(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD).replace(MARKS, "").lowercase()

    private fun shape(color: Int, focused: Boolean) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(10).toFloat()
        if (focused) setStroke(dp(2), 0xFFFFFFFF.toInt())
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        maxLines = 1
        if (bold) setTypeface(null, Typeface.BOLD)
    }

    companion object {
        const val MOVIE_PREFIX = "movie-"
        private const val COLUMNS = 7
        private const val MAX_RESULTS = 60
        private const val LATIN = "abcdefghijklmnñopqrstuvwxyz1234567890"
        private const val ARABIC = "ابتثجحخدذرزسشصضطظعغفقكلمنهويةى"
        private val MARKS = Regex("\\p{Mn}+")
    }
}
