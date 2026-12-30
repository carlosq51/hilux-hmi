package pe.hilux.hmi.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import pe.hilux.hmi.radio.Band
import pe.hilux.hmi.radio.Radio
import pe.hilux.hmi.radio.Station
import pe.hilux.hmi.radio.TunerState
import pe.hilux.hmi.ui.theme.Hmi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------- Fuente de música del inicio ----------------

/** Qué muestra la tarjeta de música del inicio. Se recuerda entre arranques. */
enum class MusicSource(val label: String) { RADIO("Radio"), SPOTIFY("Spotify") }

object MusicSourcePref {
    fun load(ctx: Context) = runCatching {
        MusicSource.valueOf(ctx.getSharedPreferences("hmi", Context.MODE_PRIVATE).getString("musicSource", "SPOTIFY")!!)
    }.getOrDefault(MusicSource.SPOTIFY)

    fun save(ctx: Context, s: MusicSource) =
        ctx.getSharedPreferences("hmi", Context.MODE_PRIVATE).edit().putString("musicSource", s.name).apply()
}

/** Píldora "Radio | Spotify" encima de la tarjeta de música. */
@Composable
fun SourceSwitch(current: MusicSource, onPick: (MusicSource) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xB30D131A))
            .border(1.dp, Hmi.GlassBorder, RoundedCornerShape(20.dp)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        MusicSource.entries.forEach { s ->
            val on = s == current
            Text(
                s.label, color = if (on) Color(0xFF0B1620) else Hmi.Text, fontSize = 13.sp,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.clip(RoundedCornerShape(17.dp)).background(if (on) Color(0xFFEEF2F6) else Color.Transparent)
                    .clickable { onPick(s) }.padding(horizontal = 14.dp, vertical = 9.dp),
            )
        }
    }
}

// ---------------- Piezas comunes ----------------

private val tilePalette = listOf(
    0xFFF2C14E, 0xFFE98A5C, 0xFF9EC9E8, 0xFFB9A3E3, 0xFF7FD1AE, 0xFFF0A0B8, 0xFFE7B98A, 0xFFA7C7F0, 0xFFCFE07A,
).map { Color(it) }

private fun tileColor(index: Int?, band: Band, khz: Int) =
    tilePalette[Math.floorMod(index ?: (khz / band.stepKhz), tilePalette.size)]

/** Desvanece el borde derecho del contenido (listas que se deslizan). */
fun Modifier.fadeEnd(width: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val w = width.toPx()
        drawRect(
            androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - w, endX = size.width),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
    }

/**
 * Cuadro con el color propio de cada emisora y la banda (FM/AM), como los logos de las radios de VW. La frecuencia
 * ya se ve grande al lado; antes aquí iban dos iniciales ("RA") que no se entendían.
 */
@Composable
fun StationTile(band: Band, khz: Int, name: String?, size: Dp, modifier: Modifier = Modifier) {
    val text = band.name
    val ctx = LocalContext.current
    val color = remember(band, khz) { tileColor(Radio.stations(ctx).colorIndex(band, khz), band, khz) }
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.24f)).background(color),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color(0xFF0B0F14), fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.36f).sp, maxLines = 1, letterSpacing = 0.5.sp)
    }
}

@Composable
private fun CircleIcon(icon: ImageVector, size: Dp, label: String, filled: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(if (filled) Color(0xFFEEF2F6) else Color(0x14FFFFFF))
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = if (filled) Color(0xFF0B0F14) else Hmi.Text, modifier = Modifier.size(size * 0.42f))
    }
}

/** Escala de la banda: marcas de las favoritas y la aguja en la frecuencia actual. */
@Composable
private fun BandScale(s: TunerState, favorites: List<Station>, modifier: Modifier) {
    Canvas(modifier) {
        val cy = size.height / 2
        drawLine(Color(0x33FFFFFF), Offset(0f, cy), Offset(size.width, cy), strokeWidth = 2.dp.toPx())
        favorites.filter { it.band == s.band }.forEach {
            val x = size.width * s.band.fraction(it.khz)
            drawLine(Color(0x88FFFFFF), Offset(x, cy - 5.dp.toPx()), Offset(x, cy + 5.dp.toPx()), strokeWidth = 2.dp.toPx())
        }
        val x = size.width * s.band.fraction(s.khz)
        drawRoundRect(Color.White, Offset(x - 2.dp.toPx(), 0f), Size(4.dp.toPx(), size.height), CornerRadius(2.dp.toPx()))
    }
}

private fun Context.openStockRadio() = runCatching {
    startActivity(Intent(Intent.ACTION_MAIN).setClassName("com.imotor.fmam", "com.imotor.fmam.view.MainActivity")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess

// ---------------- Tarjeta del inicio ----------------

/** Tarjeta de radio del inicio: mismo tamaño que la de Spotify. Tocarla abre la pantalla de radio. */
@Composable
fun RadioBar(onOpen: () -> Unit, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    val tuner = remember { Radio.tuner(ctx) }
    val stations = remember { Radio.stations(ctx) }
    val s by tuner.state.collectAsStateWithLifecycle()
    val favs by stations.favorites.collectAsStateWithLifecycle()

    // más baja que la de Spotify (sin escala) para tapar menos la camioneta.
    // Arriba: emisora · controles · frecuencia. Abajo: favoritas y el selector Radio | Spotify.
    GlassPanel(modifier.height(120.dp)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().weight(1f).clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
                StationTile(s.band, s.khz, s.name, 46.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.name ?: "Radio ${s.band.name}", color = Hmi.Text, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = if (s.muted) "En pausa" else s.rds ?: if (s.linked && s.stereo) "Estéreo" else null
                    if (sub != null) Text(sub, color = Hmi.TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                CircleIcon(Icons.Rounded.SkipPrevious, 48.dp, "Emisora anterior") { tuner.seek(false) }
                Spacer(Modifier.width(8.dp))
                // pausa / play (en radio en vivo, pausar = silenciar), píldora como la de Spotify
                Box(
                    Modifier.width(72.dp).height(46.dp).clip(RoundedCornerShape(23.dp))
                        .background(tileColor(stations.colorIndex(s.band, s.khz), s.band, s.khz))
                        .clickable(onClickLabel = if (s.muted) "Reproducir" else "Pausar") { tuner.toggleMute() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (s.muted) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, tint = Color(0xFF0B1620), modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(8.dp))
                CircleIcon(Icons.Rounded.SkipNext, 48.dp, "Emisora siguiente") { tuner.seek(true) }
                Spacer(Modifier.width(20.dp))
                Text(s.freqText, color = Hmi.Text, fontSize = 34.sp, fontWeight = FontWeight.Light)
                Spacer(Modifier.width(4.dp))
                Text(s.band.unit, color = Hmi.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // las que no caben se desvanecen en el borde (antes la última quedaba cortada) y se deslizan con el dedo
                LazyRow(Modifier.weight(1f).fadeEnd(56.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(end = 24.dp)) {
                    items(favs, key = { it.key }) { f ->
                        val on = f.band == s.band && f.khz == s.khz
                        Text(
                            f.band.format(f.khz), color = Hmi.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(19.dp))
                                .background(if (on) Color(0x339EC9E8) else Color.Transparent)
                                .border(1.dp, if (on) Color(0xFF9EC9E8) else Color(0x26FFFFFF), RoundedCornerShape(19.dp))
                                .clickable { tuner.tune(f.band, f.khz) }.padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                trailing()
            }
        }
    }
}

// ---------------- Pantalla completa (estilo VW) ----------------

@Composable
fun RadioScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = onClose)
    val tuner = remember { Radio.tuner(ctx) }
    val stations = remember { Radio.stations(ctx) }
    val s by tuner.state.collectAsStateWithLifecycle()
    val favs by stations.favorites.collectAsStateWithLifecycle()
    var showAll by remember { mutableStateOf(false) }
    val list = if (showAll) stations.all(s.band) else favs
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(10_000) } }
    val isFav = favs.any { it.band == s.band && it.khz == s.khz }

    Row(Modifier.fillMaxSize().background(Color(0xFF0B0F14)).padding(24.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        // ----- lista de emisoras -----
        Column(Modifier.width(440.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClose).padding(end = 12.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.ChevronLeft, null, tint = Hmi.Text, modifier = Modifier.size(28.dp))
                    Text("Inicio", color = Hmi.Text, fontSize = 15.sp)
                }
                Spacer(Modifier.weight(1f))
                Segmented(listOf("Favoritas", "Todas"), if (showAll) 1 else 0) { showAll = it == 1 }
            }
            if (list.isEmpty()) {
                Text(
                    if (showAll) "No hay emisoras conocidas en ${s.band.name}." else "Aún no tienes favoritas. Toca ☆ en una emisora para guardarla.",
                    color = Hmi.TextDim, fontSize = 14.sp, modifier = Modifier.padding(16.dp),
                )
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(list, key = { it.key }) { st ->
                    val on = st.band == s.band && st.khz == s.khz
                    val fav = favs.any { it.key == st.key }
                    Row(
                        Modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (on) Color(0x249EC9E8) else Color.Transparent)
                            .clickable { tuner.tune(st.band, st.khz) }.padding(start = 16.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StationTile(st.band, st.khz, st.name, 48.dp)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(st.label, color = Hmi.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${st.band.name} ${st.band.format(st.khz)}", color = Hmi.TextDim, fontSize = 13.sp)
                        }
                        if (on) Icon(Icons.Rounded.GraphicEq, null, tint = Color(0xFF9EC9E8), modifier = Modifier.size(24.dp))
                        Box(
                            Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = if (fav) "Quitar de favoritas" else "Guardar en favoritas") {
                                stations.toggleFavorite(st.band, st.khz)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, null,
                                tint = if (fav) Color(0xFFF2C14E) else Hmi.TextDim, modifier = Modifier.size(24.dp))
                        }
                    }
                }
            }
        }

        // ----- emisora actual -----
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                Segmented(Band.entries.map { it.name }, s.band.ordinal) { tuner.setBand(Band.entries[it]) }
                Spacer(Modifier.weight(1f))
                Text(listOfNotNull(if (s.rds != null) "RDS" else null, if (s.stereo) "Estéreo" else null).joinToString(" · "),
                    color = Hmi.TextDim, fontSize = 15.sp)
                Spacer(Modifier.width(20.dp))
                Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(now), color = Hmi.Text, fontSize = 18.sp)
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(28.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF1A2733), Color(0xFF101820))))
                    .border(1.dp, Color(0x12FFFFFF), RoundedCornerShape(28.dp))
                    .padding(40.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StationTile(s.band, s.khz, s.name, 200.dp)
                    Spacer(Modifier.width(32.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("SINTONIZANDO", color = Hmi.TextDim, fontSize = 13.sp, letterSpacing = 3.sp, fontWeight = FontWeight.SemiBold)
                        Text(s.name ?: "Radio ${s.band.name}", color = Hmi.Text, fontSize = 42.sp, fontWeight = FontWeight.Bold,
                            maxLines = 2, lineHeight = 46.sp, overflow = TextOverflow.Ellipsis)
                        // sintonía fina: ‹ 97.3 MHz ›
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircleIcon(Icons.Rounded.ChevronLeft, 44.dp, "Bajar frecuencia") { tuner.step(false) }
                            Text("  ${s.band.name} ${s.freqText} ${s.band.unit}  ", color = Color(0xFFCFD8E0), fontSize = 28.sp, fontWeight = FontWeight.Light)
                            CircleIcon(Icons.Rounded.ChevronRight, 44.dp, "Subir frecuencia") { tuner.step(true) }
                        }
                        Text(s.rds ?: "El texto RDS de la emisora aparecerá aquí", color = Hmi.TextDim, fontSize = 15.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.weight(1f))
                BandScale(s, favs, Modifier.fillMaxWidth().height(18.dp))
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(s.band.format(s.band.minKhz), color = Hmi.TextFaint, fontSize = 12.sp)
                    Text(s.band.format(s.band.maxKhz), color = Hmi.TextFaint, fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
                    CircleIcon(Icons.Rounded.SkipPrevious, 72.dp, "Buscar emisora anterior") { tuner.seek(false) }
                    CircleIcon(if (s.muted) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, 96.dp,
                        if (s.muted) "Reproducir" else "Pausar", filled = true) { tuner.toggleMute() }
                    CircleIcon(Icons.Rounded.SkipNext, 72.dp, "Buscar emisora siguiente") { tuner.seek(true) }
                    Row(
                        Modifier.height(56.dp).clip(RoundedCornerShape(28.dp)).border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(28.dp))
                            .clickable { stations.toggleFavorite(s.band, s.khz) }.padding(horizontal = 22.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder, null,
                            tint = if (isFav) Color(0xFFF2C14E) else Hmi.Text, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (isFav) "Guardada" else "Guardar", color = Hmi.Text, fontSize = 15.sp)
                    }
                }
            }
            run {
                // Mientras no esté enlazado el sintonizador, el sonido sigue saliendo de la radio de fábrica.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (s.linked) "Conectada a la radio de fábrica: ⏮ ⏭ y pausa la controlan. La frecuencia exacta llega con el enlace completo."
                        else "Vista previa: aún no controla el sintonizador. El sonido sigue en la radio original.",
                        color = Hmi.TextDim, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Row(
                        Modifier.clip(RoundedCornerShape(12.dp)).background(Hmi.Panel)
                            .clickable { ctx.openStockRadio() }.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Abrir radio original", color = Hmi.Text, fontSize = 14.sp)
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Rounded.OpenInNew, null, tint = Hmi.Text, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Segmented(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(22.dp)).background(Color(0x0FFFFFFF)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEachIndexed { i, l ->
            val on = i == selected
            Text(
                l, color = if (on) Color(0xFF0B0F14) else Color(0xFFCFD8E0), fontSize = 14.sp,
                fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) Color.White else Color.Transparent)
                    .clickable { onPick(i) }.padding(horizontal = 18.dp, vertical = 9.dp),
            )
        }
    }
}
