package pe.hilux.hmi.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import pe.hilux.hmi.ui.theme.Hmi

/** Animación de arranque: una línea roja se abre y aparece "HILUX" con el espaciado expandiéndose. */
@Composable
fun WelcomeAnimation(onFinished: () -> Unit) {
    val line = remember { Animatable(0f) }
    val text = remember { Animatable(0f) }
    val exit = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        launch { line.animateTo(1f, tween(1100, easing = FastOutSlowInEasing)) }
        launch { text.animateTo(1f, tween(1600, delayMillis = 500, easing = FastOutSlowInEasing)) }.join()
        kotlinx.coroutines.delay(700)
        exit.animateTo(0f, tween(600, easing = LinearEasing))
        onFinished()
    }

    Box(
        Modifier.fillMaxSize().alpha(exit.value).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "HILUX",
                color = Hmi.Text,
                fontSize = 64.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = (4 + 24 * text.value).sp,
                modifier = Modifier.alpha(text.value),
            )
            Spacer(Modifier.height(16.dp))
            Canvas(Modifier.fillMaxWidth(0.6f).height(4.dp)) {
                val half = size.width / 2 * line.value
                val cx = size.width / 2
                drawLine(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, Hmi.Accent, Color.Transparent),
                        startX = cx - half, endX = cx + half,
                    ),
                    start = Offset(cx - half, size.height / 2),
                    end = Offset(cx + half, size.height / 2),
                    strokeWidth = size.height,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text("SRV", color = Hmi.TextDim, fontSize = 18.sp, letterSpacing = 8.sp, modifier = Modifier.alpha(text.value))
        }
    }
}
