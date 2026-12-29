package pe.hilux.hmi.radio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import dalvik.system.DexFile
import dalvik.system.PathClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.lang.reflect.Modifier
import kotlin.coroutines.resume

/**
 * Analizador de la radio de fábrica (SOLO LECTURA).
 * Lee el código de las apps de iMotor (sus APK son legibles por cualquier app) y de los jar del sistema, y lista:
 *  - las interfaces AIDL (los "comandos" que aceptan sus servicios): métodos, parámetros, números de transacción;
 *  - constantes de texto que parecen acciones de broadcast o claves de ajustes;
 *  - cómo se identifican los servicios (descriptor del binder), sin mandarles ningún comando.
 * No modifica nada ni llama a ningún método de la radio.
 */
object RadioAnalyzer {

    private val PACKAGES = listOf("com.imotor.fmam", "com.clw.vehicleinfos")
    private val SYSTEM_SERVICES = listOf("im_radio_service", "im_mcu_service", "im_audio_service", "im_vehicle_service", "im_vehicle_system_service")
    private val FRAMEWORK_DIRS = listOf("/system/framework", "/system_ext/framework", "/vendor/framework", "/product/framework")
    private val INTERESTING = listOf("radio", "tuner", "fm", "mcu", "imotor", "vehicle", "can", "band", "freq")

    suspend fun run(context: Context, progress: (String) -> Unit = {}): String = withContext(Dispatchers.IO) {
        val out = StringBuilder()
        fun line(s: String = "") { out.appendLine(s) }
        line("== ANALIZADOR DE RADIO (Hilux HMI) ==")
        line("Equipo: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.DISPLAY}")
        line()

        // 1) Servicios del sistema: existen y cómo se identifican (sin llamarlos)
        progress("Servicios del sistema…")
        line("== SERVICIOS DEL SISTEMA ==")
        val sm = runCatching { Class.forName("android.os.ServiceManager") }.getOrNull()
        val getService = runCatching { sm?.getMethod("getService", String::class.java) }.getOrNull()
        if (getService == null) line("ServiceManager no accesible")
        for (name in SYSTEM_SERVICES) {
            val b = runCatching { getService?.invoke(null, name) as IBinder? }.getOrNull()
            line("  $name: " + if (b == null) "no encontrado/no accesible" else "descriptor=${runCatching { b.interfaceDescriptor }.getOrElse { "?" }}")
        }
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val all = sm?.getMethod("listServices")?.invoke(null) as Array<String>?
            all?.filter { s -> INTERESTING.any { s.contains(it, true) } || s.startsWith("im_") }?.sorted()
                ?.let { line("  servicios relacionados: ${it.joinToString()}") }
        }
        line()

        // 2) Servicio exportado de la radio: su descriptor (se conecta y se desconecta, sin comandos)
        progress("Servicio de la radio…")
        line("== SERVICIO RadioService (exportado) ==")
        line("  " + bindDescriptor(context, ComponentName("com.imotor.fmam", "com.imotor.radiosupport.radio.RadioService")))
        line("  " + bindDescriptor(context, ComponentName("com.imotor.fmam", "com.imotor.fmam.service.TaService")))
        line()

        // 3) Código de las apps de fábrica
        for (pkg in PACKAGES) {
            progress("Leyendo $pkg…")
            val ai = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
            line("== APP $pkg ==")
            if (ai == null) { line("  no instalada"); line(); continue }
            val paths = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            line("  APK: ${paths.joinToString()}")
            analyzeCode(paths, ::line, appFilter = { true })
            line()
        }

        // 4) Jars del sistema con clases de iMotor (ahí suele vivir la interfaz de im_radio_service)
        progress("Buscando en el sistema…")
        line("== JARS DEL SISTEMA ==")
        val jars = FRAMEWORK_DIRS.flatMap { d -> File(d).listFiles()?.filter { it.name.endsWith(".jar") || it.name.endsWith(".apk") }.orEmpty() }
        val related = jars.filter { j -> INTERESTING.any { j.name.contains(it, true) } }
        line("  jars relacionados por nombre: ${related.joinToString { it.name }.ifEmpty { "ninguno" }}")
        val classNames = mutableMapOf<String, List<String>>()
        for (j in jars) {
            val names = dexEntries(j.path) ?: continue
            val hits = names.filter(::isTunerRelated)
            if (hits.isNotEmpty()) classNames[j.path] = hits
        }
        if (classNames.isEmpty()) line("  (no se pudieron leer clases de iMotor en los jars; pueden estar precompilados)")
        for ((jar, names) in classNames) {
            line("  $jar: ${names.size} clases")
            analyzeCode(listOf(jar), ::line, appFilter = ::isTunerRelated, classLimit = 400)
        }
        // También interfaces que el sistema ya trae cargadas (por si el jar está precompilado)
        for (guess in listOf("android.os.IRadioService", "android.os.IMcuManager", "com.imotor.radio.IRadioService", "android.imotor.IRadioService")) {
            runCatching { Class.forName(guess) }.getOrNull()?.let { line("  clase del sistema encontrada: $guess"); describeAidl(it, ::line) }
        }
        line()
        line("== FIN ==")
        out.toString()
    }

    /** Clases de iMotor o de radio FM/AM; descarta las del módem celular, que en Android también se llaman "radio". */
    private fun isTunerRelated(n: String): Boolean {
        val cellular = listOf("android.hardware.radio.", "android.telephony", "com.android.internal.telephony", "com.android.phone")
        if (cellular.any { n.startsWith(it) }) return false
        return n.contains("imotor", true) || n.contains("broadcastradio", true) || n.contains("radio", true) || n.contains("tuner", true)
    }

    private suspend fun bindDescriptor(context: Context, cn: ComponentName): String {
        var conn: ServiceConnection? = null
        val result = withTimeoutOrNull(4000) {
            suspendCancellableCoroutine { cont ->
                val c = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        val d = runCatching { service?.interfaceDescriptor }.getOrNull()
                        if (cont.isActive) cont.resume("${cn.shortClassName}: conectado, descriptor=${d ?: "(vacío)"}")
                    }
                    override fun onServiceDisconnected(name: ComponentName?) {}
                    override fun onNullBinding(name: ComponentName?) { if (cont.isActive) cont.resume("${cn.shortClassName}: conecta pero no ofrece interfaz") }
                }
                conn = c
                val ok = runCatching {
                    context.bindService(Intent().setComponent(cn), c, Context.BIND_AUTO_CREATE)
                }.getOrElse { e -> if (cont.isActive) cont.resume("${cn.shortClassName}: rechazado (${e.javaClass.simpleName}: ${e.message})"); return@suspendCancellableCoroutine }
                if (!ok && cont.isActive) cont.resume("${cn.shortClassName}: no se pudo conectar")
            }
        }
        conn?.let { runCatching { context.unbindService(it) } }
        return result ?: "${cn.shortClassName}: sin respuesta en 4 s"
    }

    /** Nombres de clases de un apk/jar (incluye el dex precompilado del sistema si el apk no lo trae). */
    @Suppress("DEPRECATION")
    private fun dexEntries(path: String): List<String>? =
        runCatching {
            val dex = DexFile(path)
            try { dex.entries().toList() } finally { runCatching { dex.close() } }
        }.getOrNull()

    private fun analyzeCode(paths: List<String>, line: (String) -> Unit, appFilter: (String) -> Boolean, classLimit: Int = 3000) {
        val names = paths.flatMap { dexEntries(it).orEmpty() }.distinct()
        if (names.isEmpty()) { line("  no se pudo leer la lista de clases"); return }
        line("  clases: ${names.size}")
        val loader = PathClassLoader(paths.joinToString(File.pathSeparator), RadioAnalyzer::class.java.classLoader?.parent)
        val mine = names.filter(appFilter).take(classLimit)

        // AIDL: toda interfaz con una clase interna $Stub
        val stubs = mine.filter { it.endsWith("\$Stub") }
        line("  interfaces AIDL: ${stubs.size}")
        for (stub in stubs) {
            val iface = runCatching { loader.loadClass(stub.removeSuffix("\$Stub")) }.getOrNull() ?: continue
            describeAidl(iface, line, runCatching { loader.loadClass(stub) }.getOrNull())
        }

        // Clases con nombre de servicio/gestor/constantes: métodos públicos y textos constantes
        val notable = mine.filter { n ->
            val simple = n.substringAfterLast('.')
            !n.contains("\$Stub") && !simple.startsWith("R$") &&
                listOf("Radio", "Tuner", "Mcu", "Manager", "Constant", "Action", "Config", "Key", "Service", "Receiver", "Protocol", "Cmd", "Command").any { simple.contains(it) }
        }.filter { n -> listOf("imotor", "radio", "clw", "mcu").any { n.contains(it, true) } }.take(120)
        line("  clases destacadas: ${notable.size}")
        for (n in notable) {
            val c = runCatching { loader.loadClass(n) }.getOrNull()
            if (c == null) { line("    $n (no carga)"); continue }
            line("    clase $n${if (c.isInterface) " (interfaz)" else ""}")
            runCatching {
                c.declaredFields.filter { Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && (it.type == String::class.java || it.type == Int::class.javaPrimitiveType) }
                    .take(80).forEach { f ->
                        f.isAccessible = true
                        val v = runCatching { f.get(null) }.getOrNull()
                        line("      const ${f.name} = ${if (v is String) "\"$v\"" else v}")
                    }
            }
            runCatching {
                c.declaredMethods.filter { Modifier.isPublic(it.modifiers) }.take(60).forEach { m ->
                    line("      ${m.returnType.simpleName} ${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                }
            }.onFailure { line("      (métodos no legibles: ${it.javaClass.simpleName})") }
        }
    }

    private fun describeAidl(iface: Class<*>, line: (String) -> Unit, stub: Class<*>? = null) {
        line("    AIDL ${iface.name}")
        val st = stub ?: runCatching { Class.forName(iface.name + "\$Stub", false, iface.classLoader) }.getOrNull()
        st?.let { s ->
            runCatching { s.getDeclaredField("DESCRIPTOR").apply { isAccessible = true }.get(null) }.getOrNull()
                ?.let { line("      DESCRIPTOR = $it") }
            val tx = runCatching {
                s.declaredFields.filter { it.name.startsWith("TRANSACTION_") }.associate { f ->
                    f.isAccessible = true; f.name.removePrefix("TRANSACTION_") to (f.get(null) as Int)
                }
            }.getOrDefault(emptyMap())
            runCatching {
                iface.declaredMethods.sortedBy { tx[it.name] ?: 999 }.forEach { m ->
                    line("      [${tx[m.name] ?: "?"}] ${m.returnType.simpleName} ${m.name}(${m.parameterTypes.joinToString { it.name }})")
                }
            }.onFailure { line("      (métodos no legibles: ${it.javaClass.simpleName}) transacciones=$tx") }
        }
    }
}
