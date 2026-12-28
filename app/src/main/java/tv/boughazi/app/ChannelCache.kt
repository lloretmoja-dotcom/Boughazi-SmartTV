package tv.boughazi.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Copia de la lista oficial de canales guardada en la propia tele. Sirve para
 * abrir al instante y para que los canales sigan saliendo si el servidor está
 * apagado. Cada cuenta tiene su copia.
 */
class ChannelCache(context: Context) {

    private val folder: File = context.applicationContext.filesDir

    private fun file(userId: String) = File(folder, "canales_$userId.json.gz")

    suspend fun save(userId: String, channels: List<Channel>): Unit = withContext(Dispatchers.IO) {
        try {
            // Una lista vacía del servidor borra la copia (por ejemplo, acceso caducado).
            if (channels.isEmpty()) {
                file(userId).delete()
                return@withContext
            }
            val list = JSONArray()
            channels.forEach { c ->
                list.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("numero", c.channelNumber ?: JSONObject.NULL)
                        .put("nombre", c.name)
                        .put("categoria", c.category)
                        .put("logo", c.logoUrl ?: JSONObject.NULL)
                        .put("enlace", c.streamUrl)
                )
            }
            // Se escribe aparte y se cambia al final, para no dejar la copia a medias.
            val temp = File(folder, "canales_$userId.tmp")
            GZIPOutputStream(temp.outputStream()).bufferedWriter().use { it.write(list.toString()) }
            temp.renameTo(file(userId))
        } catch (e: Exception) {
            // Sin copia: la aplicación sigue funcionando como antes.
        }
    }

    suspend fun load(userId: String): List<Channel> = withContext(Dispatchers.IO) {
        try {
            val saved = file(userId)
            if (!saved.exists()) return@withContext emptyList<Channel>()
            val text = GZIPInputStream(saved.inputStream()).bufferedReader().use { it.readText() }
            val list = JSONArray(text)
            List(list.length()) { i ->
                val o = list.getJSONObject(i)
                Channel(
                    id = o.getString("id"),
                    channelNumber = if (o.isNull("numero")) null else o.getInt("numero"),
                    name = o.optString("nombre", ""),
                    category = o.optString("categoria", "General"),
                    logoUrl = if (o.isNull("logo")) null else o.getString("logo"),
                    streamUrl = o.optString("enlace", "")
                )
            }
        } catch (e: Exception) {
            emptyList<Channel>()
        }
    }

    fun delete(userId: String) {
        file(userId).delete()
    }
}
