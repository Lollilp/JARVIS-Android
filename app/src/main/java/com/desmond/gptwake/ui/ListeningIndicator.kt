package com.desmond.gptwake.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.cos
import kotlin.math.sin

enum class IndicatorMode(val periodMs: Int?) {
    IDLE(null), LOADING(2400), LISTENING(12000), LAUNCHING(2000),
    VOICE(5000), PAUSED(null), ERROR(null),
}

@Composable
fun ListeningIndicator(mode: IndicatorMode, amplitude: () -> Float, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val tint = when (mode) {
        IndicatorMode.IDLE, IndicatorMode.PAUSED -> scheme.outline
        IndicatorMode.ERROR -> scheme.error
        IndicatorMode.LAUNCHING, IndicatorMode.LOADING -> scheme.tertiary
        else -> scheme.primary
    }
    val phase = remember { Animatable(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(mode, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            phase.snapTo(0f)
            val period = mode.periodMs
            if (period != null) {
                while (true) {
                    phase.animateTo(360f, tween(period, easing = LinearEasing))
                    phase.snapTo(0f)
                }
            }
        }
    }
    val active = mode == IndicatorMode.LISTENING || mode == IndicatorMode.VOICE
    Canvas(modifier) {
        val r = size.minDimension / 2f
        val c = center
        val level = if (active) amplitude().coerceIn(0f,1f) else 0f
        val glow = if (active) 0.22f + level*0.30f else 0.10f
        drawCircle(Brush.radialGradient(listOf(tint.copy(alpha=glow), tint.copy(alpha=0f)),
            center=c, radius=r*0.84f), radius=r*0.84f)
        for (ring in listOf(.94f,.83f,.66f,.52f,.34f)) {
            drawCircle(tint.copy(alpha=.34f), r*ring, style=Stroke(r*.008f))
        }
        for (i in 0 until 60) {
            val a = i * Math.PI / 30.0
            val outer = r*.94f
            val inner = r*(if(i%5==0) .87f else .91f)
            drawLine(tint.copy(alpha=.65f),
                c+Offset((cos(a)*inner).toFloat(),(sin(a)*inner).toFloat()),
                c+Offset((cos(a)*outer).toFloat(),(sin(a)*outer).toFloat()), r*.009f)
        }
        rotate(phase.value, c) {
            for (i in 0 until 6) {
                val rr=r*.75f
                drawArc(tint.copy(alpha=.90f), i*60f, 43f, false,
                    topLeft=c-Offset(rr,rr), size=Size(rr*2,rr*2), style=Stroke(r*.045f))
            }
        }
        rotate(-phase.value, c) {
            for (i in 0 until 8) {
                val rr=r*.59f
                drawArc(tint.copy(alpha=.72f), i*45f, 26f, false,
                    topLeft=c-Offset(rr,rr), size=Size(rr*2,rr*2), style=Stroke(r*.018f))
            }
        }
        val core=r*(.23f+level*.045f)
        drawCircle(tint.copy(alpha=.18f+level*.18f),core)
        val triangle=Path().apply {
            moveTo(c.x-core*.84f,c.y-core*.48f)
            lineTo(c.x+core*.84f,c.y-core*.48f)
            lineTo(c.x,c.y+core*.96f)
            close()
        }
        drawPath(triangle,tint.copy(alpha=.30f+level*.35f))
        drawPath(triangle,tint,style=Stroke(r*.021f))
    }
}
