package pe.hilux.hmi.radio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Sube un reporte a dpaste.com (sin cuenta ni llaves) y devuelve los códigos cortos, uno por parte
 * (dpaste acepta textos de tamaño limitado). El texto queda en https://dpaste.com/<código>.txt por 30 días;
 * es público pero no listado, y solo lleva datos técnicos de la radio.
 */
object ReportUpload {
    private const val CHUNK = 180_000

    suspend fun upload(text: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val parts = text.chunked(CHUNK)
            parts.mapIndexed { i, part ->
                if (i > 0) delay(1500)   // dpaste permite ~1 subida por segundo
                post(part, "Hilux HMI analisis radio ${i + 1}/${parts.size}")
            }
        }
    }

    private fun post(content: String, title: String): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val body = "content=${enc(content)}&title=${enc(title)}&syntax=text&expiry_days=30".toByteArray()
        val conn = (URL("https://dpaste.com/api/v2/").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000; readTimeout = 30_000
            setRequestProperty("User-Agent", "HiluxHMI")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        conn.outputStream.use { it.write(body) }
        val code = conn.responseCode
        if (code != 201 && code != 200) error("dpaste respondió $code")
        val url = conn.getHeaderField("Location") ?: conn.inputStream.bufferedReader().readText().trim()
        return url.trimEnd('/').substringAfterLast('/')
    }
}
