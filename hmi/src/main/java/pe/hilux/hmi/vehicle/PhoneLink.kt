package pe.hilux.hmi.vehicle

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import org.json.JSONObject
import pe.hilux.hmi.media.PhoneMedia
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Enlace con la app "Hilux Link" del celular.
 * El celular es el hotspot, así que es la puerta de enlace de la red WiFi del radio:
 * el radio se conecta a <gateway>:5005 y recibe una línea JSON por muestra:
 *   {"v":1,"pitch":-2.1,"roll":0.4}
 */
class PhoneLink(private val context: Context, private val fixedHost: String? = null) {

    val readings: Flow<PhoneReading> = flow {
        while (currentCoroutineContext().isActive) {
            val gateway = fixedHost ?: findGateway()
            if (gateway == null) {
                emit(PhoneReading())
                delay(3000)
                continue
            }
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(gateway, PORT), 3000)
                    socket.soTimeout = 4000 // el celular manda 20 líneas por segundo: 4 s sin nada = se cayó, reconectar
                    socket.keepAlive = true
                    socket.tcpNoDelay = true
                    val reader = socket.getInputStream().bufferedReader()
                    PhoneMedia.output = socket.getOutputStream()      // botones de música hacia el celular
                    while (currentCoroutineContext().isActive) {
                        val line = reader.readLine() ?: break
                        // una línea dañada se descarta; antes cortaba toda la conexión
                        val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                        if (json.optString("t") == "media") { PhoneMedia.receive(json); continue }
                        emit(
                            PhoneReading(
                                connected = true,
                                pitchDeg = json.optDouble("pitch", 0.0).toFloat(),
                                rollDeg = json.optDouble("roll", 0.0).toFloat(),
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
            PhoneMedia.disconnected()
            emit(PhoneReading())
            delay(1000)
        }
    }.flowOn(Dispatchers.IO)

    private fun findGateway(): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.getLinkProperties(cm.activeNetwork)?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress?.let { return it }
        @Suppress("DEPRECATION")
        val dhcp = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).dhcpInfo?.gateway ?: 0
        if (dhcp == 0) return null
        return "${dhcp and 0xff}.${dhcp shr 8 and 0xff}.${dhcp shr 16 and 0xff}.${dhcp shr 24 and 0xff}"
    }

    companion object {
        const val PORT = 5005
    }
}
