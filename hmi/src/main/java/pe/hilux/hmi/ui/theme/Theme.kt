package pe.hilux.hmi.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Hmi {
    val Background = Color(0xFF06090D)
    val BackgroundLift = Color(0xFF142030)     // halo detrás de la camioneta
    val Panel = Color(0xFF10161E)               // paneles opacos (diagnóstico, cajón)
    val Glass = Color(0x12FFFFFF)               // paneles de vidrio
    val GlassBorder = Color(0x1CFFFFFF)
    val PanelBorder = Color(0xFF1E2833)
    val Track = Color(0x22FFFFFF)               // fondo de barras y arcos
    val Text = Color(0xFFEEF2F6)
    val TextDim = Color(0xFFA9B4C0)            // más contraste: se lee de reojo y de día
    val TextFaint = Color(0xFF6E7A88)
    val Accent = Color(0xFFE5333B)              // rojo Toyota: marca y alertas
    val AccentCool = Color(0xFF5FD4FF)          // azul hielo: datos
    val Ok = Color(0xFF3FE08E)
    val Warn = Color(0xFFF2B33D)
}

@Composable
fun HmiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Hmi.Background,
            surface = Hmi.Panel,
            primary = Hmi.Accent,
            secondary = Hmi.AccentCool,
            onBackground = Hmi.Text,
            onSurface = Hmi.Text,
        ),
        content = content,
    )
}
