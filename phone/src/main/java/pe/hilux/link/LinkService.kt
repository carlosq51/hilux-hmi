package pe.hilux.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import pe.hilux.hmi.media.MediaCommand
import pe.hilux.hmi.media.MediaSessions
import pe.hilux.hmi.media.NowPlaying
import pe.hilux.hmi.media.PhoneMedia
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Estado que la pantalla del celular muestra. */
data class LinkStatus(
    val running: Boolean = false,
    val clients: Int = 0,
    val pitch: Float = 0f,
    val roll: Float = 0f,
    val calibrated: Boolean = false,
    /** Por dónde está conectado el radio: "WiFi (hotspot)", "red de CarPlay", "Bluetooth". */
    val via: String? = null,
)

/**
 * Servicio en primer plano: lee la gravedad, calcula la inclinación y la envía a los radios
 * conectados (una línea JSON cada 50 ms), por WiFi (TCP 5005: el celular es el hotspot y el radio lo encuentra
 * como su puerta de enlace) o por Bluetooth (RFCOMM, cuando el WiFi lo ocupa CarPlay / Android Auto).
 */
class LinkService : Service(), SensorEventListener {

    private lateinit var sensors: SensorManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var server: ServerSocket? = null
    /**
     * Un radio conectado. Cada uno tiene su propia cola y su propio hilo que escribe: así un radio que se cayó
     * (WiFi que se corta, radio apagado sin cerrar la conexión) no traba el envío a los demás ni a la conexión
     * nueva del mismo radio. Si su cola se llena (unos 3 s sin poder escribir), se le da por muerto.
     */
    private class Client(val input: java.io.InputStream, val output: java.io.OutputStream, val via: String = "WiFi (hotspot)", val close: () -> Unit) {
        val queue = LinkedBlockingQueue<ByteArray>(64)
        @Volatile var alive = true
    }
    private var btServer: android.bluetooth.BluetoothServerSocket? = null
    private val clients = CopyOnWriteArrayList<Client>()
    @Volatile private var running = false

    private var gravity = V3(0f, 0f, 9.81f)
    private var haveGravity = false
    private var tilt: TiltCalculator? = null
    /** Música del celular (Spotify en Android Auto, etc.): se manda al radio y el radio manda los botones. */
    private var media: MediaSessions? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        tilt = loadCalibration(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CALIBRATE -> { calibrate(); return START_STICKY }
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
        }
        if (running) return START_STICKY
        running = true

        ServiceCompat.startForeground(
            this, 1, notification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HiluxLink:sensors").apply { acquire() }

        val sensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)

        media = MediaSessions(this).also { it.start() }
        thread(name = "link-accept") { acceptLoop() }
        thread(name = "link-bt") { btAcceptLoop() }
        thread(name = "link-out") { outLoop() }
        thread(name = "link-send") { sendLoop() }
        publish()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        sensors.unregisterListener(this)
        media?.stop()
        runCatching { server?.close() }
        runCatching { btServer?.close() }
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        wakeLock?.let { if (it.isHeld) it.release() }
        _status.value = LinkStatus(calibrated = tilt != null)
        super.onDestroy()
    }

    // ---------------- Sensores ----------------

    override fun onSensorChanged(event: SensorEvent) {
        val g = V3(event.values[0], event.values[1], event.values[2])
        // filtro pasa bajos: quita vibración del camino
        gravity = if (!haveGravity) g else gravity + (g - gravity) * 0.12f
        haveGravity = true
        if (tilt == null) calibrate() // primera vez: se calibra con la posición actual
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun calibrate() {
        if (!haveGravity) return
        tilt = TiltCalculator.calibrate(gravity).also { saveCalibration(this, it) }
        publish()
    }

    private fun currentAngles(): Pair<Float, Float> = tilt?.angles(gravity) ?: (0f to 0f)

    // ---------------- Red ----------------

    private fun acceptLoop() {
        // Si el puerto quedó tomado (el servicio se reinició hace un instante) se reintenta, en vez de
        // quedarse sin servidor hasta reabrir la app.
        while (running) {
            try {
                ServerSocket().use { ss ->
                    ss.reuseAddress = true                  // antes de bind, si no no tiene efecto
                    ss.bind(InetSocketAddress(PORT))
                    server = ss
                    while (running) {
                        val socket = ss.accept()
                        socket.tcpNoDelay = true
                        socket.keepAlive = true
                        val via = if (socket.inetAddress.isLoopbackAddress) "vista previa" else "WiFi (hotspot)"
                        addClient(Client(socket.getInputStream(), socket.getOutputStream(), via) { socket.close() })
                    }
                }
            } catch (_: Exception) {
                if (running) Thread.sleep(1000)
            }
        }
    }

    /**
     * Bluetooth: cuando CarPlay / Android Auto inalámbrico se queda con el WiFi del celular ya no hay hotspot,
     * pero el celular sigue emparejado con el radio. El radio se conecta a este servicio RFCOMM y recibe
     * exactamente las mismas líneas que por WiFi.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun btAcceptLoop() {
        while (running) {
            try {
                val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
                val allowed = Build.VERSION.SDK_INT < 31 ||
                    checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (adapter == null || !adapter.isEnabled || !allowed) { Thread.sleep(5000); continue }
                adapter.listenUsingInsecureRfcommWithServiceRecord("Hilux Link", BT_UUID).use { ss ->
                    btServer = ss
                    while (running) {
                        val s = ss.accept()
                        addClient(Client(s.inputStream, s.outputStream, "Bluetooth") { s.close() })
                    }
                }
            } catch (_: Exception) {
                if (running) Thread.sleep(2000)
            }
        }
    }

    /**
     * CarPlay / Android Auto inalámbrico: el celular está conectado al WiFi del radio, así que el radio es la
     * puerta de enlace de esa red. Si no hay ningún radio conectado, se le llama a él (puerto 5005).
     */
    private fun outLoop() {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        var wait = 3000L
        while (running) {
            try { Thread.sleep(wait) } catch (_: InterruptedException) { return }
            if (clients.isNotEmpty()) { wait = 3000L; continue }
            // si no aparece el radio, se espera cada vez más (hasta 15 s) para no gastar batería
            wait = (wait * 2).coerceAtMost(15_000L)
            @Suppress("DEPRECATION")
            val nets = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
            for (n in nets) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) continue
                // una red con internet (la de la casa, la del trabajo) no es la del radio: la de CarPlay no tiene internet
                if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) continue
                val gw = cm.getLinkProperties(n)?.routes
                    ?.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }?.gateway ?: continue
                val socket = runCatching { n.socketFactory.createSocket() }.getOrNull() ?: continue
                try {
                    socket.connect(InetSocketAddress(gw, PORT), 2000)
                    socket.tcpNoDelay = true
                    socket.keepAlive = true
                    addClient(Client(socket.getInputStream(), socket.getOutputStream(), "red de CarPlay") { socket.close() })
                    wait = 3000L
                    break
                } catch (_: Exception) {
                    runCatching { socket.close() }
                }
            }
        }
    }

    private fun addClient(client: Client) {
        clients += client
        send(client, PhoneMedia.encode(media?.now?.value, withArt = true).toByteArray())   // lo que suena, con carátula
        thread(name = "link-write") {
            try {
                val out = client.output
                while (running && client.alive) {
                    val bytes = client.queue.poll(1, TimeUnit.SECONDS) ?: continue
                    out.write(bytes)
                    // junta lo que ya esté en cola en un solo envío
                    while (true) { out.write(client.queue.poll() ?: break) }
                    out.flush()
                }
            } catch (_: Exception) {
            }
            drop(client)
        }
        thread(name = "link-cmd") { readCommands(client) }
        publish()
    }

    /** Botones de música que manda el radio: {"cmd":"NEXT"} → a la app que está sonando en el celular. */
    private fun readCommands(client: Client) {
        runCatching {
            val reader = client.input.bufferedReader()
            while (running && client.alive) {
                val line = reader.readLine() ?: break
                val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                if (json.optString("t") == "report") { receiveReport(json.optString("text")); continue }
                val cmd = runCatching { MediaCommand.valueOf(json.optString("cmd")) }.getOrNull() ?: continue
                main.post {
                    // si se dio el permiso después de iniciar, empieza a leer ahora
                    media?.start()
                    media?.command(cmd)
                }
            }
        }
        drop(client)   // el radio cerró la conexión
    }

    /** Reporte del analizador de radio que mandó el radio: se guarda para compartirlo desde la pantalla. */
    private fun receiveReport(text: String) {
        val f = java.io.File(cacheDir, "reportes").apply { mkdirs() }.resolve("analisis_radio.txt")
        runCatching { f.writeText(text) }
        _report.value = f
    }

    private fun send(client: Client, bytes: ByteArray) {
        if (client.alive && !client.queue.offer(bytes)) drop(client)
    }

    private fun drop(client: Client) {
        if (!client.alive) return
        client.alive = false
        runCatching { client.close() }
        clients.remove(client)
        publish()
    }

    private var lastMedia: NowPlaying? = null
    private var lastArtKey = 0

    private fun sendLoop() {
        var tick = 0
        while (running) {
            val (pitch, roll) = currentAngles()
            val line = String.format(Locale.US, "{\"v\":1,\"pitch\":%.2f,\"roll\":%.2f}\n", pitch, roll).toByteArray()
            for (client in clients) send(client, line)
            // música: al cambiar algo (con carátula si cambió la canción) y cada 2 s para corregir la posición
            val now = media?.now?.value
            if (now !== lastMedia || tick % 40 == 0) {
                val key = now?.let { PhoneMedia.artKey(it) } ?: 0
                val bytes = PhoneMedia.encode(now, withArt = key != lastArtKey).toByteArray()
                lastArtKey = key; lastMedia = now
                for (client in clients) send(client, bytes)
            }
            if (tick % 100 == 0) main.post { media?.start() }        // por si el permiso se dio con el enlace activo
            if (tick++ % 4 == 0) publish()  // la pantalla del celular se actualiza a 5 Hz
            Thread.sleep(50)
        }
    }

    private fun publish() {
        val (pitch, roll) = currentAngles()
        _status.value = LinkStatus(running, clients.size, pitch, roll, tilt != null, clients.firstOrNull()?.via)
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Enlace con el radio", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Hilux Link activo")
            .setContentText("Enviando inclinación al radio")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val PORT = 5005
        /** Servicio Bluetooth del enlace (el mismo en el radio). */
        val BT_UUID: java.util.UUID = java.util.UUID.fromString("5a6c1e2b-8f3d-4c71-9b0e-48494c555831")
        const val ACTION_CALIBRATE = "pe.hilux.link.CALIBRATE"
        const val ACTION_STOP = "pe.hilux.link.STOP"
        private const val CHANNEL = "link"
        private const val PREFS = "link"

        private val _status = MutableStateFlow(LinkStatus())
        val status: StateFlow<LinkStatus> = _status

        private val _report = MutableStateFlow<java.io.File?>(null)
        /** Último reporte del analizador de radio recibido del radio. */
        val report: StateFlow<java.io.File?> = _report

        private fun saveCalibration(ctx: Context, t: TiltCalculator) {
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("cal", t.toArray().joinToString(",")).apply()
        }

        private fun loadCalibration(ctx: Context): TiltCalculator? =
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getString("cal", null)
                ?.split(",")?.mapNotNull { it.toFloatOrNull() }
                ?.takeIf { it.size == 6 }
                ?.let { TiltCalculator.fromArray(it.toFloatArray()) }
    }
}
