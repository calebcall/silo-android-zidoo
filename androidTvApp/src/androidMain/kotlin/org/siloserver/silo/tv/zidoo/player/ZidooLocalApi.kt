package org.siloserver.silo.tv.zidoo.player

import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The player's own loopback service. No redirects, proxy or credentials. */
internal suspend fun localZidooRequest(path: String): JSONObject? = withContext(Dispatchers.IO) {
    var connection: HttpURLConnection? = null
    try {
        connection = (URL("http://127.0.0.1:9529/$path")
            .openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            connectTimeout = 1_000
            readTimeout = 1_000
            instanceFollowRedirects = false
            useCaches = false
        }
        if (connection.responseCode != 200) return@withContext null
        val body = connection.inputStream.bufferedReader().use { reader ->
            val buffer = CharArray(4096)
            val text = StringBuilder()
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (text.length + count > 65_536) return@withContext null
                text.append(buffer, 0, count)
            }
            text.toString()
        }
        JSONObject(body)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } finally {
        connection?.disconnect()
    }
}
