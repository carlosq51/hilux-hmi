package pe.hilux.hmi.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Conversión de frecuencias entre la radio del sistema y el HMI: si esto falla, se sintonizaría mal. */
class RadioMathTest {

    @Test fun fmEnDecenasDeKhz() {
        assertEquals(10, ImotorRadio.fmScale(9730))
        assertEquals(97_300, ImotorRadio.toKhz(ImotorRadio.BAND_FM1, 9730))
    }

    @Test fun fmEnKhz() = assertEquals(97_300, ImotorRadio.toKhz(1, 97_300))

    @Test fun fmEnCentenasDeKhz() = assertEquals(106_300, ImotorRadio.toKhz(2, 1063))

    @Test fun amEnKhz() = assertEquals(1160, ImotorRadio.toKhz(ImotorRadio.BAND_MW1, 1160))

    @Test fun valoresRarosNoSeAdivinan() {
        assertNull(ImotorRadio.toKhz(ImotorRadio.BAND_FM1, 0))
        assertNull(ImotorRadio.toKhz(ImotorRadio.BAND_FM1, 5000))
        assertNull(ImotorRadio.toKhz(ImotorRadio.BAND_MW1, 97_300))
        assertNull(ImotorRadio.toKhz(-1, 9730))
    }

    @Test fun idaYVueltaFm() {
        // lo que hace FactoryTuner.tune: kHz → unidad del sistema → kHz
        for (scale in listOf(1, 10, 100)) {
            val raw = 89_700 / scale
            assertEquals(89_700, ImotorRadio.toKhz(ImotorRadio.BAND_FM1, raw))
        }
    }

    @Test fun textoDeLaEmisora() {
        assertEquals(Band.FM to 97_300, parseFrequency("FM 97.3"))
        assertEquals(Band.FM to 106_300, parseFrequency("Radiomar", "106,3 MHz"))
        assertEquals(Band.AM to 1160, parseFrequency("AM 1160"))
        assertNull(parseFrequency("Radiomar", null))
    }

    @Test fun formatoDeBanda() {
        assertEquals("97.3", Band.FM.format(97_300))
        assertEquals("1160", Band.AM.format(1160))
        assertEquals(Band.FM.minKhz, Band.FM.clamp(50_000))
    }
}
