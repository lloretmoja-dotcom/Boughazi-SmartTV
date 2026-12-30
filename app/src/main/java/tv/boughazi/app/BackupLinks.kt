package tv.boughazi.app

import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Enlaces de repuesto para un canal que no abre: otros canales de la lista
 * con el mismo nombre y país, y los de la lista pública en abierto de
 * iptv-org para ese país.
 */
object BackupLinks {

    private const val MAX_LINKS = 4

    /** Listas por país ya descargadas: código → (nombre del canal → enlaces). */
    private val cache = ConcurrentHashMap<String, Map<String, List<String>>>()

    suspend fun find(channel: Channel, all: List<Channel>): List<String> = withContext(Dispatchers.IO) {
        val key = nameKey(channel.name)
        if (key.isEmpty()) return@withContext emptyList<String>()
        val links = LinkedHashSet<String>()
        all.forEach {
            if (it.category == channel.category && nameKey(it.name) == key) links.add(it.streamUrl)
        }
        val code = CountryFlags.codeFor(channel.category)
        if (code != null) countryList(code)[key]?.let { links.addAll(it) }
        links.remove(channel.streamUrl)
        links.take(MAX_LINKS)
    }

    private fun countryList(code: String): Map<String, List<String>> {
        cache[code]?.let { return it }
        // iptv-org llama "uk" al Reino Unido.
        val file = if (code == "GB") "uk" else code.lowercase(Locale.ROOT)
        return try {
            val connection = URL("https://iptv-org.github.io/iptv/countries/$file.m3u")
                .openConnection() as HttpURLConnection
            connection.connectTimeout = 6000
            connection.readTimeout = 6000
            val text = try {
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
            val result = HashMap<String, MutableList<String>>()
            var name = ""
            text.lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.startsWith("#EXTINF")) {
                    name = nameKey(line.substringAfterLast(','))
                } else if (line.startsWith("http") && name.isNotEmpty()) {
                    result.getOrPut(name) { mutableListOf() }.add(line)
                    name = ""
                }
            }
            cache[code] = result
            result
        } catch (e: Exception) {
            // Sin lista (sin internet o país sin archivo): no se guarda,
            // para volver a intentarlo otra vez.
            emptyMap()
        }
    }

    /** El mismo canal aunque venga escrito un poco distinto ("La 1 HD", "La 1 (1080p)"). */
    private fun nameKey(name: String): String {
        val clean = Normalizer.normalize(name.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
            .trim()
            .replace(Regex("\\b(uhd|fhd|hd|sd|4k)$"), " ")
            .replace(Regex("[^a-z0-9\\u0600-\\u06ff]+"), " ")
            .trim()
        return if (clean.matches(Regex("canal \\d+"))) "" else clean
    }
}
