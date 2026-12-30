package pe.hilux.hmi.vehicle

import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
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
import kotlin.concurrent.thread

/**
 * Enlace con la app "Hilux Link" del celular.
 * Por WiFi (el celular es el hotspot: el radio se conecta a <gateway>:5005) o, si no hay, por Bluetooth (RFCOMM
 * con un celular emparejado). En los dos casos recibe una línea JSON por muestra:
 *   {"v":1,"pitch":-2.1,"roll":0.4}
 */
class PhoneLink(private val context: Context, private val fixedHost: String? = null) {

    /** Una conexión abierta con el celular, por WiFi o por Bluetooth. */
    private class Conn(val input: java.io.InputStream, val output: java.io.OutputStream, val close: () -> Unit)

    val readings: Flow<PhoneReading> = flow {
        while (currentCoroutineContext().isActive) {
            startServer()
            val conn = openWifi() ?: openIncoming() ?: openBluetooth()
            if (conn == null) {
                emit(PhoneReading())
                delay(3000)
                continue
            }
            // El celular manda 20 líneas por segundo: 4 s sin nada = se cayó, reconectar (el Bluetooth no tiene
            // tiempo de espera propio, así que lo vigila un hilo).
            val lastLine = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
            val watchdog = thread(name = "link-watchdog", isDaemon = true) {
                try {
                    while (true) {
                        Thread.sleep(1000)
                        if (System.currentTimeMillis() - lastLine.get() > 4000) { runCatching { conn.close() }; break }
                    }
                } catch (_: InterruptedException) {}
            }
            try {
                val reader = conn.input.bufferedReader()
                PhoneMedia.output = conn.output      // botones de música hacia el celular
                while (currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    lastLine.set(System.currentTimeMillis())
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
            } catch (_: Exception) {
            } finally {
                watchdog.interrupt()
                runCatching { conn.close() }
            }
            PhoneMedia.disconnected()
            emit(PhoneReading())
            delay(1000)
        }
    }.flowOn(Dispatchers.IO)

    /** WiFi: el celular es el hotspot, o sea la puerta de enlace. */
    private fun openWifi(): Conn? {
        val gateway = fixedHost ?: findGateway() ?: return null
        return runCatching {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(gateway, PORT), 3000)
                socket.keepAlive = true
                socket.tcpNoDelay = true
                Conn(socket.getInputStream(), socket.getOutputStream()) { socket.close() }
            } catch (e: Exception) { socket.close(); throw e }
        }.getOrNull()
    }

    /**
     * Red de CarPlay / Android Auto inalámbrico: ahí el radio es el que da el WiFi y el celular se conecta a él,
     * así que es Hilux Link el que llama al radio (a su puerta de enlace, puerto 5005). Se atiende aquí.
     */
    private fun openIncoming(): Conn? {
        while (true) {
            val s = incoming.poll() ?: return null
            if (s.isClosed) continue
            runCatching { s.tcpNoDelay = true; s.keepAlive = true }
            return runCatching { Conn(s.getInputStream(), s.getOutputStream()) { s.close() } }.getOrNull() ?: continue
        }
    }

    /**
     * Bluetooth: con CarPlay / Android Auto inalámbrico el celular deja el hotspot, pero sigue emparejado con el
     * radio. Se prueba el servicio "Hilux Link" en los celulares emparejados, primero el último que funcionó.
     */
    @SuppressLint("MissingPermission")
    private fun openBluetooth(): Conn? {
        if (fixedHost != null) return null
        val adapter = runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull() ?: return null
        val devices = runCatching { if (adapter.isEnabled) adapter.bondedDevices.toList() else emptyList() }.getOrDefault(emptyList())
        if (devices.isEmpty()) return null
        val prefs = context.getSharedPreferences("link", Context.MODE_PRIVATE)
        val last = prefs.getString("bt_last", null)
        val candidates = devices
            .filter { it.address == last || it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.PHONE }
            .sortedBy { if (it.address == last) 0 else 1 }
        runCatching { adapter.cancelDiscovery() }
        for (d in candidates) {
            val sock = runCatching { d.createInsecureRfcommSocketToServiceRecord(BT_UUID) }.getOrNull() ?: continue
            try {
                sock.connect()
                prefs.edit().putString("bt_last", d.address).apply()
                return Conn(sock.inputStream, sock.outputStream) { sock.close() }
            } catch (_: Exception) {
                runCatching { sock.close() }
            }
        }
        return null
    }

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
        private val incoming = java.util.concurrent.LinkedBlockingQueue<Socket>()
        @Volatile private var serverStarted = false

        /** Escucha en el puerto 5005 del radio las conexiones que inicia el celular (red de CarPlay). */
        private fun startServer() {
            if (serverStarted) return
            serverStarted = true
            thread(name = "link-server", isDaemon = true) {
                while (true) {
                    try {
                        java.net.ServerSocket().use { ss ->
                            ss.reuseAddress = true
                            ss.bind(InetSocketAddress(PORT))
                            while (true) {
                                val s = ss.accept()
                                // solo se guarda la más reciente: las viejas se cierran
                                while (true) { val old = incoming.poll() ?: break; runCatching { old.close() } }
                                incoming.offer(s)
                            }
                        }
                    } catch (_: Exception) {
                        Thread.sleep(2000)
                    }
                }
            }
        }
        /** Igual que en Hilux Link (LinkService.BT_UUID). */
        val BT_UUID: java.util.UUID = java.util.UUID.fromString("5a6c1e2b-8f3d-4c71-9b0e-48494c555831")
    }
}
