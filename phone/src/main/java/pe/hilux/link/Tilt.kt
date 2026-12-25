package pe.hilux.link

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** Vector 3D mínimo. */
data class V3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = V3(x * s, y * s, z * s)
    infix fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun norm(): V3 { val l = sqrt(this dot this); return if (l < 1e-6f) this else this * (1f / l) }
}

/**
 * Convierte la gravedad medida por el celular en cabeceo y balanceo del vehículo.
 *
 * Calibración (camioneta en plano): la gravedad define "arriba". "Adelante" se toma como la
 * dirección hacia la que apunta la parte trasera del celular (pantalla mirando al conductor);
 * si el celular está acostado, se usa el borde superior. Así funciona en vertical u horizontal.
 */
class TiltCalculator(private var up: V3, private var forward: V3) {
    private val right get() = forward cross up

    /** @return (cabeceo, balanceo) en grados. Cabeceo + = nariz arriba; balanceo + = lado derecho abajo. */
    fun angles(gravity: V3): Pair<Float, Float> {
        val g = gravity.norm()
        val u = g dot up
        val pitch = Math.toDegrees(atan2(-(g dot forward), u).toDouble()).toFloat()
        val roll = Math.toDegrees(atan2(-(g dot right), u).toDouble()).toFloat()
        return pitch to roll
    }

    fun toArray() = floatArrayOf(up.x, up.y, up.z, forward.x, forward.y, forward.z)

    companion object {
        fun calibrate(gravity: V3): TiltCalculator {
            val up = gravity.norm()
            var cand = V3(0f, 0f, -1f)                        // sale por la espalda del celular
            if (abs(cand dot up) > 0.8f) cand = V3(0f, 1f, 0f) // celular acostado: borde superior
            val forward = (cand - up * (cand dot up)).norm()
            return TiltCalculator(up, forward)
        }

        fun fromArray(a: FloatArray) = TiltCalculator(V3(a[0], a[1], a[2]), V3(a[3], a[4], a[5]))
    }
}
