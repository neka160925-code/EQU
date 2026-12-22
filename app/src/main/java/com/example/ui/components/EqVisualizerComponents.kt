package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.SpatialAudio
import androidx.compose.ui.geometry.CornerRadius
import com.example.R
import com.example.data.model.EQ_FREQUENCY_LABELS
import com.example.dsp.DspTelemetry
import com.example.dsp.LimiterLedZone
import com.example.dsp.SpectrumMeterState
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Computes normalized bass intensity [0f..1f] from low bands (31Hz, 62Hz, 125Hz)
 * to drive dynamic cyan -> neon green -> warm amber OLED glow accents.
 */
fun computeBassIntensity(bandsDb: List<Float>): Float {
    if (bandsDb.size < 3) return 0f
    val avgLow = (bandsDb[0].coerceAtLeast(0f) + bandsDb[1].coerceAtLeast(0f) + bandsDb[2].coerceAtLeast(0f)) / 3f
    return (avgLow / 10f).coerceIn(0f, 1f)
}

@Composable
fun bassReactiveAccentColor(intensity: Float): Color {
    val cyan = MaterialTheme.colorScheme.secondary
    val neon = MaterialTheme.colorScheme.primary
    val amber = MaterialTheme.colorScheme.tertiary
    val target = when {
        intensity < 0.5f -> lerp(cyan, neon, intensity * 2f)
        else -> lerp(neon, amber, (intensity - 0.5f) * 2f)
    }
    val animated by animateColorAsState(targetValue = target, label = "bass_accent")
    return animated
}

@Composable
fun EqResponseCurveCanvas(
    appliedBandsDb: List<Float>,
    spectrumState: SpectrumMeterState,
    mbcLowActive: Boolean,
    highPassSubsonicActive: Boolean,
    smartStereoActive: Boolean,
    isEnabled: Boolean,
    isMomentaryBypassed: Boolean,
    onRequestAudioPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val errorColor = MaterialTheme.colorScheme.error
    val outlineColor = MaterialTheme.colorScheme.outline
    val surfaceLow = MaterialTheme.colorScheme.surfaceContainerLowest
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    val bassIntensity = remember(appliedBandsDb, spectrumState.bassEnergy) {
        (computeBassIntensity(appliedBandsDb) * 0.65f + spectrumState.bassEnergy * 0.55f).coerceIn(0f, 1f)
    }
    val dynamicBassColor = bassReactiveAccentColor(bassIntensity)
    val effectiveActive = isEnabled && !isMomentaryBypassed

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(176.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(surfaceLow)
            .border(
                width = 1.dp,
                color = if (isMomentaryBypassed) {
                    tertiaryColor.copy(alpha = 0.8f)
                } else {
                    dynamicBassColor.copy(alpha = 0.35f + spectrumState.bassEnergy * 0.35f)
                },
                shape = RoundedCornerShape(18.dp)
            )
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val bands = if (appliedBandsDb.size == 10) appliedBandsDb else List(10) { 0f }

            // 1. Subsonic Filter Zone (<45 Hz)
            val subsonicWidth = w * 0.13f
            val subsonicColor = if (highPassSubsonicActive) errorColor else primaryColor
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        subsonicColor.copy(alpha = if (highPassSubsonicActive) 0.24f else 0.12f),
                        Color.Transparent
                    ),
                    startX = 0f,
                    endX = subsonicWidth
                ),
                topLeft = Offset.Zero,
                size = Size(subsonicWidth, h)
            )
            drawLine(
                color = subsonicColor.copy(alpha = 0.45f),
                start = Offset(subsonicWidth, 0f),
                end = Offset(subsonicWidth, h),
                strokeWidth = 1.2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
            )

            // 2. MBC Centered Bass Zone (<120 Hz)
            if (mbcLowActive && effectiveActive) {
                val mbcZoneWidth = w * 0.25f
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            secondaryColor.copy(alpha = 0.12f),
                            Color.Transparent
                        ),
                        startX = subsonicWidth,
                        endX = mbcZoneWidth
                    ),
                    topLeft = Offset(subsonicWidth, 0f),
                    size = Size((mbcZoneWidth - subsonicWidth).coerceAtLeast(1f), h)
                )
            }

            // 2b. Smart Stereo Aperture Zone (2 kHz - 8 kHz = ~62% to 90% width)
            if (smartStereoActive && effectiveActive) {
                val stereoStart = w * 0.62f
                val stereoEnd = w * 0.90f
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            secondaryColor.copy(alpha = 0.11f),
                            primaryColor.copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        startX = stereoStart,
                        endX = stereoEnd
                    ),
                    topLeft = Offset(stereoStart, 0f),
                    size = Size((stereoEnd - stereoStart).coerceAtLeast(1f), h)
                )
            }

            // 3. Studio Grid (+12, +6, 0, -6, -12 dB)
            val gridFractions = listOf(0.12f, 0.31f, 0.50f, 0.69f, 0.88f)
            gridFractions.forEachIndexed { idx, frac ->
                val y = h * frac
                drawLine(
                    color = if (idx == 2) outlineColor else outlineColor.copy(alpha = 0.32f),
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = if (idx == 2) 1.5f else 1f,
                    pathEffect = if (idx == 2) null else PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                )
            }

            // Vertical frequency guide lines
            val stepX = w / 9f
            for (i in 1..8) {
                val x = i * stepX
                drawLine(
                    color = outlineColor.copy(alpha = 0.16f),
                    start = Offset(x, 0f),
                    end = Offset(x, h),
                    strokeWidth = 1f
                )
            }

            // 3b. Live FFT Spectrum Analyzer Bars behind the EQ curve (reacting to real Visualizer audio)
            val fftBars = spectrumState.bars
            if (spectrumState.isVisualizerActive && fftBars.isNotEmpty()) {
                val barCount = fftBars.size
                val slotWidth = w / barCount.toFloat()
                val barWidth = (slotWidth * 0.64f).coerceAtLeast(2.dp.toPx())
                val gap = (slotWidth - barWidth) / 2f

                fftBars.forEachIndexed { idx, magnitude ->
                    val clamped = magnitude.coerceIn(0f, 1f)
                    if (clamped > 0.015f) {
                        val barH = (clamped * h * 0.86f).coerceAtLeast(3.dp.toPx())
                        val x = idx * slotWidth + gap
                        val topY = h - barH
                        val isLowBar = idx <= 5
                        val barAccent = when {
                            isLowBar -> dynamicBassColor
                            idx >= 15 && smartStereoActive -> secondaryColor
                            else -> primaryColor
                        }
                        val barAlpha = if (isLowBar) {
                            (0.28f + spectrumState.bassEnergy * 0.36f).coerceAtMost(0.68f)
                        } else {
                            0.26f + clamped * 0.24f
                        }
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    barAccent.copy(alpha = barAlpha),
                                    barAccent.copy(alpha = barAlpha * 0.22f)
                                ),
                                startY = topY,
                                endY = h
                            ),
                            topLeft = Offset(x, topY),
                            size = Size(barWidth, barH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                        // Bright RTA peak cap
                        drawRoundRect(
                            color = barAccent.copy(alpha = (barAlpha + 0.28f).coerceAtMost(0.95f)),
                            topLeft = Offset(x, topY),
                            size = Size(barWidth, 2.5.dp.toPx()),
                            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
                        )
                    }
                }
            }

            // 4. Compute Smooth Bezier Curve Points
            val points = bands.mapIndexed { idx, db ->
                val displayDb = if (effectiveActive) db.coerceIn(-12f, 12f) else 0f
                val normalized = (12f - displayDb) / 24f
                val y = (h * 0.12f) + normalized * (h * 0.76f)
                Offset(idx * stepX, y)
            }

            // Ghost EQ curve while momentarily bypassed
            if (isMomentaryBypassed) {
                val ghostPoints = bands.mapIndexed { idx, db ->
                    val normalized = (12f - db.coerceIn(-12f, 12f)) / 24f
                    val y = (h * 0.12f) + normalized * (h * 0.76f)
                    Offset(idx * stepX, y)
                }
                val ghostPath = Path().apply {
                    moveTo(ghostPoints.first().x, ghostPoints.first().y)
                    for (i in 0 until ghostPoints.lastIndex) {
                        val p0 = ghostPoints[i]
                        val p1 = ghostPoints[i + 1]
                        val cx = (p0.x + p1.x) / 2f
                        cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                    }
                }
                drawPath(
                    path = ghostPath,
                    color = mutedColor.copy(alpha = 0.35f),
                    style = Stroke(
                        width = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                    )
                )
            }

            val linePath = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (i in 0 until points.lastIndex) {
                    val p0 = points[i]
                    val p1 = points[i + 1]
                    val cx = (p0.x + p1.x) / 2f
                    cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                }
            }

            val fillPath = Path().apply {
                addPath(linePath)
                lineTo(points.last().x, h)
                lineTo(points.first().x, h)
                close()
            }

            val strokeLeadColor = if (effectiveActive) dynamicBassColor else tertiaryColor
            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        strokeLeadColor.copy(alpha = if (effectiveActive) 0.24f else 0.08f),
                        secondaryColor.copy(alpha = if (effectiveActive) 0.08f else 0.02f),
                        Color.Transparent
                    )
                )
            )

            // Outer OLED neon bloom
            if (effectiveActive) {
                drawPath(
                    path = linePath,
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            dynamicBassColor.copy(alpha = 0.34f),
                            secondaryColor.copy(alpha = 0.26f),
                            primaryColor.copy(alpha = 0.24f)
                        )
                    ),
                    style = Stroke(width = 11f, cap = StrokeCap.Round)
                )
            }

            // Crisp core Bezier trace
            drawPath(
                path = linePath,
                brush = Brush.horizontalGradient(
                    colors = if (effectiveActive) {
                        listOf(dynamicBassColor, secondaryColor, primaryColor)
                    } else {
                        listOf(mutedColor, mutedColor)
                    }
                ),
                style = Stroke(width = 3.5f, cap = StrokeCap.Round)
            )

            // Frequency control nodes
            points.forEachIndexed { idx, pt ->
                val nodeColor = when {
                    !effectiveActive -> mutedColor
                    idx <= 2 -> dynamicBassColor
                    else -> secondaryColor
                }
                drawCircle(color = surfaceLow, radius = 6.5f, center = pt)
                drawCircle(color = nodeColor, radius = 4f, center = pt)
            }
        }

        // Top-Left Subsonic Zone Badge
        Surface(
            color = (if (highPassSubsonicActive) errorColor else primaryColor).copy(alpha = 0.16f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.align(Alignment.TopStart)
        ) {
            Text(
                text = if (highPassSubsonicActive) "SUBSÓNICO <45 Hz CORTE" else "BAJOS <120 Hz MONO",
                style = MaterialTheme.typography.labelSmall,
                color = if (highPassSubsonicActive) errorColor else primaryColor,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        // Top-Right Status Badge (Bypass A/B or Smart Stereo / RTA Live)
        Surface(
            color = when {
                isMomentaryBypassed -> tertiaryColor.copy(alpha = 0.24f)
                smartStereoActive -> secondaryColor.copy(alpha = 0.18f)
                else -> secondaryColor.copy(alpha = 0.14f)
            },
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.align(Alignment.TopEnd)
        ) {
            Text(
                text = when {
                    isMomentaryBypassed -> "A/B · AUDIO ORIGINAL"
                    smartStereoActive -> "ESTÉREO 2–8 kHz · RTA"
                    else -> "MBC <120 Hz"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (isMomentaryBypassed) tertiaryColor else secondaryColor,
                fontWeight = if (isMomentaryBypassed) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        // Bottom-Right Live Spectrum Activation Pill if RECORD_AUDIO permission not granted yet
        if (!spectrumState.hasAudioPermission) {
            Surface(
                color = secondaryColor.copy(alpha = 0.18f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .border(1.dp, secondaryColor.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                    .clickable(onClick = onRequestAudioPermission)
                    .testTag("enable_visualizer_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = "Activar analizador de espectro en vivo",
                        tint = secondaryColor,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Activar Espectro RTA",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        } else {
            Text(
                text = if (spectrumState.isVisualizerActive) "RTA EN VIVO" else "RTA EN ESPERA",
                style = MaterialTheme.typography.labelSmall,
                color = if (spectrumState.isVisualizerActive) primaryColor.copy(alpha = 0.85f) else mutedColor.copy(alpha = 0.65f),
                modifier = Modifier.align(Alignment.BottomEnd)
            )
        }

        Text(
            text = "-12 dB",
            style = MaterialTheme.typography.labelSmall,
            color = mutedColor.copy(alpha = 0.65f),
            modifier = Modifier.align(Alignment.BottomStart)
        )
    }
}

/**
 * Hardware-style Limiter Gain Reduction (GR) LED Meter.
 * Lights up in real time when the master limiter (-1.0 dB, 10:1) catches peaks,
 * warning the user with green -> amber -> red LEDs if approaching saturation.
 */
@Composable
fun LimiterGainReductionLedBar(
    spectrumState: SpectrumMeterState,
    limiterEnabled: Boolean,
    onRequestAudioPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val safeColor = MaterialTheme.colorScheme.primary
    val warnColor = MaterialTheme.colorScheme.tertiary
    val clipColor = MaterialTheme.colorScheme.error
    val inactiveLed = MaterialTheme.colorScheme.surfaceContainerHighest
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    val statusColor by animateColorAsState(
        targetValue = when {
            !spectrumState.hasAudioPermission || !spectrumState.isVisualizerActive -> mutedColor
            spectrumState.limiterZone == LimiterLedZone.CLIP_WARNING -> clipColor
            spectrumState.limiterZone == LimiterLedZone.LIMITING -> warnColor
            spectrumState.limiterZone == LimiterLedZone.SAFE -> safeColor
            else -> mutedColor
        },
        label = "limiter_led_status"
    )

    val statusLabel = when {
        !spectrumState.hasAudioPermission -> "REQUIERE PERMISO"
        !spectrumState.isVisualizerActive -> "SIN SEÑAL"
        spectrumState.limiterZone == LimiterLedZone.CLIP_WARNING ->
            if (limiterEnabled) "PICO ALTO · LIMITANDO" else "¡CERCA DE SATURACIÓN!"
        spectrumState.limiterZone == LimiterLedZone.LIMITING -> "LIMITADOR ACTIVO"
        spectrumState.limiterZone == LimiterLedZone.SAFE -> "SEÑAL LIMPIA"
        else -> "EN ESPERA"
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (spectrumState.limiterZone == LimiterLedZone.CLIP_WARNING) {
                    clipColor.copy(alpha = 0.75f)
                } else {
                    statusColor.copy(alpha = 0.35f)
                },
                shape = RoundedCornerShape(14.dp)
            )
            .then(
                if (!spectrumState.hasAudioPermission) {
                    Modifier.clickable(onClick = onRequestAudioPermission)
                } else {
                    Modifier
                }
            )
            .testTag("limiter_gr_led_meter")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    // Glowing hardware LED indicator dot
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = "LIMITADOR GR",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Surface(
                        color = statusColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Text(
                    text = if (spectrumState.isVisualizerActive) {
                        String.format(Locale.US, "GR -%.1f dB", spectrumState.gainReductionDb)
                    } else {
                        "GR 0.0 dB"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }

            // 16-Segment Studio LED Bar (Gain Reduction 0..8 dB scale)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
            ) {
                val segments = 16
                val gapPx = 3.dp.toPx()
                val segW = (size.width - gapPx * (segments - 1)) / segments
                val grNorm = (spectrumState.gainReductionDb / 8f).coerceIn(0f, 1f)
                val peakNorm = (spectrumState.peakHoldGrDb / 8f).coerceIn(0f, 1f)
                val activeCount = (grNorm * segments).toInt()
                val peakIndex = ((peakNorm * segments).toInt() - 1).coerceIn(-1, segments - 1)

                for (i in 0 until segments) {
                    val segColor = when {
                        i < 7 -> safeColor
                        i < 12 -> warnColor
                        else -> clipColor
                    }
                    val isLit = i < activeCount
                    val isPeakHold = i == peakIndex && peakNorm > 0.03f
                    val drawColor = when {
                        isLit -> segColor
                        isPeakHold -> segColor.copy(alpha = 0.9f)
                        else -> inactiveLed
                    }
                    drawRoundRect(
                        color = drawColor,
                        topLeft = Offset(i * (segW + gapPx), 0f),
                        size = Size(segW, size.height),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "0 dB",
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedColor.copy(alpha = 0.7f)
                )
                Text(
                    text = "-3 dB",
                    style = MaterialTheme.typography.labelSmall,
                    color = warnColor.copy(alpha = 0.75f)
                )
                Text(
                    text = "-6 dB",
                    style = MaterialTheme.typography.labelSmall,
                    color = clipColor.copy(alpha = 0.8f)
                )
                Text(
                    text = "SATURACIÓN",
                    style = MaterialTheme.typography.labelSmall,
                    color = clipColor.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/**
 * Custom hardware-style rotary knob with 270-degree luminous progress arc,
 * machined OLED metallic dial, vertical drag adjustment, and double-tap reset to 0 dB.
 */
@Composable
fun RotaryHardwareKnob(
    label: String,
    subLabel: String,
    valueDb: Float,
    valueRange: ClosedFloatingPointRange<Float> = -6f..12f,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = ""
) {
    val haptic = LocalHapticFeedback.current
    val normalized = ((valueDb - valueRange.start) / (valueRange.endInclusive - valueRange.start))
        .coerceIn(0f, 1f)

    val arcColor = bassReactiveAccentColor(normalized)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val dialOuter = MaterialTheme.colorScheme.surfaceContainerHigh
    val dialInner = MaterialTheme.colorScheme.surfaceContainerLowest
    val tickColor = MaterialTheme.colorScheme.outline

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(110.dp)
                .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
                .pointerInput(valueRange) {
                    detectTapGestures(
                        onDoubleTap = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onValueChange(0f)
                        }
                    )
                }
                .pointerInput(valueDb, valueRange) {
                    var currentVal = valueDb
                    detectVerticalDragGestures { change, dragAmount ->
                        change.consume()
                        val deltaDb = -dragAmount * 0.08f
                        currentVal = (currentVal + deltaDb).coerceIn(valueRange.start, valueRange.endInclusive)
                        onValueChange(currentVal)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val outerRadius = (size.minDimension / 2f) - 6.dp.toPx()
                val arcRadius = outerRadius - 4.dp.toPx()
                val startAngle = 135f
                val maxSweep = 270f

                // Perimeter calibration ticks (15 marks)
                for (i in 0..14) {
                    val frac = i / 14f
                    val angleDeg = startAngle + frac * maxSweep
                    val rad = angleDeg * (PI / 180.0)
                    val innerR = outerRadius + 1.dp.toPx()
                    val outerR = outerRadius + 4.5.dp.toPx()
                    val activeTick = frac <= normalized
                    drawLine(
                        color = if (activeTick) arcColor else tickColor.copy(alpha = 0.55f),
                        start = Offset(
                            center.x + (cos(rad) * innerR).toFloat(),
                            center.y + (sin(rad) * innerR).toFloat()
                        ),
                        end = Offset(
                            center.x + (cos(rad) * outerR).toFloat(),
                            center.y + (sin(rad) * outerR).toFloat()
                        ),
                        strokeWidth = if (i == 0 || i == 7 || i == 14) 2.2f else 1.3f,
                        cap = StrokeCap.Round
                    )
                }

                // Background 270-degree track
                drawArc(
                    color = trackColor,
                    startAngle = startAngle,
                    sweepAngle = maxSweep,
                    useCenter = false,
                    topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                    size = Size(arcRadius * 2f, arcRadius * 2f),
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                )

                // Luminous glow behind active progress arc
                val sweep = maxSweep * normalized
                if (sweep > 1f) {
                    drawArc(
                        color = arcColor.copy(alpha = 0.28f),
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                        size = Size(arcRadius * 2f, arcRadius * 2f),
                        style = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        color = arcColor,
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                        size = Size(arcRadius * 2f, arcRadius * 2f),
                        style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // Machined hardware knob body
                val bodyRadius = arcRadius - 10.dp.toPx()
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(dialOuter, dialInner),
                        center = Offset(center.x - bodyRadius * 0.25f, center.y - bodyRadius * 0.25f),
                        radius = bodyRadius * 1.4f
                    ),
                    radius = bodyRadius,
                    center = center
                )
                drawCircle(
                    color = tickColor.copy(alpha = 0.7f),
                    radius = bodyRadius,
                    center = center,
                    style = Stroke(width = 1.2.dp.toPx())
                )

                // Rotating indicator notch
                val pointerAngleRad = (startAngle + sweep) * (PI / 180.0)
                val pStart = Offset(
                    center.x + (cos(pointerAngleRad) * (bodyRadius * 0.36f)).toFloat(),
                    center.y + (sin(pointerAngleRad) * (bodyRadius * 0.36f)).toFloat()
                )
                val pEnd = Offset(
                    center.x + (cos(pointerAngleRad) * (bodyRadius * 0.82f)).toFloat(),
                    center.y + (sin(pointerAngleRad) * (bodyRadius * 0.82f)).toFloat()
                )
                drawLine(
                    color = arcColor,
                    start = pStart,
                    end = pEnd,
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Center dB readout inside the dial
            Text(
                text = String.format(Locale.US, "%+.1f", valueDb),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = arcColor
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            Text(
                text = subLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

/**
 * Press-and-hold Momentary A/B Bypass button:
 * disables DynamicsProcessing strictly while pressed so the user can A/B compare
 * original audio vs BassAI EQ instantaneously.
 */
@Composable
fun MomentaryBypassButton(
    isBypassed: Boolean,
    onBypassChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val bgColor by animateColorAsState(
        targetValue = if (isBypassed) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "ab_bg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isBypassed) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
        },
        label = "ab_border"
    )
    val contentColor = if (isBypassed) {
        MaterialTheme.colorScheme.tertiary
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .border(1.5.dp, borderColor, RoundedCornerShape(14.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onBypassChanged(true)
                    waitForUpOrCancellation()
                    onBypassChanged(false)
                }
            }
            .testTag("ab_bypass_button"),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.CompareArrows,
                contentDescription = "Comparar audio original y ecualizado",
                tint = contentColor,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = if (isBypassed) {
                    "A/B · AUDIO ORIGINAL (SIN EQ)"
                } else {
                    "MANTÉN A/B · COMPARAR CON ORIGINAL"
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = contentColor
            )
        }
    }
}

@Composable
fun TenBandEqualizerDeck(
    userBandsDb: List<Float>,
    telemetry: DspTelemetry,
    spectrumState: SpectrumMeterState,
    limiterEnabled: Boolean,
    extraBassDb: Float,
    onBandChanged: (Int, Float) -> Unit,
    onSubBassKnobChanged: (Float) -> Unit,
    onPunchKnobChanged: (Float) -> Unit,
    onMomentaryBypassChanged: (Boolean) -> Unit,
    onExtraBassChanged: (Float) -> Unit,
    onRequestAudioPermission: () -> Unit,
    onResetFlat: () -> Unit,
    onSavePresetClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bassIntensity = remember(telemetry.appliedBandsDb, spectrumState.bassEnergy) {
        (computeBassIntensity(telemetry.appliedBandsDb) * 0.65f + spectrumState.bassEnergy * 0.55f).coerceIn(0f, 1f)
    }
    val dynamicBorder = bassReactiveAccentColor(bassIntensity)

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        tonalElevation = 1.dp,
        modifier = modifier
            .fillMaxWidth()
            .border(
                1.dp,
                dynamicBorder.copy(alpha = 0.35f),
                MaterialTheme.shapes.large
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = dynamicBorder,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "Consola DSP · PreEQ 10 Bandas",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (telemetry.isTransitioning) {
                                "Transición DSP suave (1.0 s)..."
                            } else if (telemetry.smartStereoActive) {
                                "Multi-Canal · Bajos <120 Hz + Estéreo 2–8 kHz"
                            } else {
                                "DynamicsProcessing · 31 Hz – 16 kHz"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onResetFlat,
                        modifier = Modifier.testTag("reset_eq_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = "Restablecer ecualizador a plano",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = onSavePresetClick,
                        modifier = Modifier.testTag("save_preset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Save,
                            contentDescription = stringResource(R.string.cd_save_preset),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Guardar",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            // Live Smooth Bezier Curve + Real-Time Visualizer FFT Spectrum + Subsonic Filter Zone
            EqResponseCurveCanvas(
                appliedBandsDb = telemetry.appliedBandsDb,
                spectrumState = spectrumState,
                mbcLowActive = telemetry.mbcLowBandActive,
                highPassSubsonicActive = telemetry.highPassSubsonicActive,
                smartStereoActive = telemetry.smartStereoActive,
                isEnabled = telemetry.isEnabled,
                isMomentaryBypassed = telemetry.isMomentaryBypassed,
                onRequestAudioPermission = onRequestAudioPermission
            )

            // Hardware Limiter Gain Reduction LED Meter
            LimiterGainReductionLedBar(
                spectrumState = spectrumState,
                limiterEnabled = limiterEnabled,
                onRequestAudioPermission = onRequestAudioPermission
            )

            // Tactile Momentary A/B Bypass Button
            MomentaryBypassButton(
                isBypassed = telemetry.isMomentaryBypassed,
                onBypassChanged = onMomentaryBypassChanged
            )

            // Hardware Rotary Knobs Deck: Sub-Bass (31-62Hz) & Punch (125Hz)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                        RoundedCornerShape(16.dp)
                    )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RotaryHardwareKnob(
                        label = "Sub-Bass",
                        subLabel = "31 – 62 Hz",
                        valueDb = userBandsDb.getOrElse(0) { 0f },
                        onValueChange = onSubBassKnobChanged,
                        testTag = "knob_subbass"
                    )
                    RotaryHardwareKnob(
                        label = "Punch",
                        subLabel = "125 Hz",
                        valueDb = userBandsDb.getOrElse(2) { 0f },
                        onValueChange = onPunchKnobChanged,
                        testTag = "knob_punch"
                    )
                }
            }

            // DSP Safety Telemetry Strip (Pre-amp + App Trim, Loudness, Smart Stereo, MBC)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DspMetricChip(
                    label = if (telemetry.activeAppGainOffsetDb != 0f) {
                        String.format(Locale.US, "Pre %+.1f", telemetry.activeAppGainOffsetDb)
                    } else {
                        stringResource(R.string.preamp_label)
                    },
                    value = String.format(Locale.US, "%.1f dB", telemetry.inputGainDb),
                    accent = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.weight(1f)
                )
                DspMetricChip(
                    label = "Loudness ${telemetry.volumePercent}%",
                    value = if (kotlin.math.abs(telemetry.loudnessBoostDb) >= 0.05f) {
                        String.format(Locale.US, "%+.1f dB", telemetry.loudnessBoostDb)
                    } else {
                        "0.0 dB"
                    },
                    accent = dynamicBorder,
                    modifier = Modifier.weight(1.05f)
                )
                DspMetricChip(
                    label = "Estéreo 2–8k",
                    value = if (telemetry.smartStereoActive) "ABIERTO" else "MONO",
                    accent = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(0.95f)
                )
                DspMetricChip(
                    label = "MBC <120Hz",
                    value = if (telemetry.mbcLowBandActive) {
                        String.format(Locale.US, "%.1f:1", telemetry.mbcLowRatio)
                    } else {
                        "OFF"
                    },
                    accent = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(0.95f)
                )
            }

            // Interactive 10-Band Vertical Faders
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(206.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (index in 0 until 10) {
                    val gainDb = userBandsDb.getOrElse(index) { 0f }
                    VerticalEqBandFader(
                        frequencyLabel = EQ_FREQUENCY_LABELS[index],
                        gainDb = gainDb,
                        isBassBand = index <= 2,
                        bassAccent = dynamicBorder,
                        onGainChange = { newVal -> onBandChanged(index, newVal) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag("eq_band_$index")
                    )
                }
            }

            // Extra Bass Boost Slider
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Bajos Extra (Drive Subgrave)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Surface(
                        color = dynamicBorder.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = String.format(Locale.US, "+%.1f dB", extraBassDb),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = dynamicBorder,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Slider(
                    value = extraBassDb,
                    onValueChange = onExtraBassChanged,
                    valueRange = 0f..8f,
                    steps = 15,
                    colors = SliderDefaults.colors(
                        thumbColor = dynamicBorder,
                        activeTrackColor = dynamicBorder,
                        inactiveTrackColor = MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("extra_bass_slider")
                )
            }
        }
    }
}

@Composable
private fun VerticalEqBandFader(
    frequencyLabel: String,
    gainDb: Float,
    isBassBand: Boolean,
    bassAccent: Color,
    onGainChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeColor = if (isBassBand) bassAccent else MaterialTheme.colorScheme.secondary
    val trackBg = MaterialTheme.colorScheme.surfaceContainerHighest
    var trackHeightPx by remember { mutableFloatStateOf(1f) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = String.format(Locale.US, "%+.0f", gainDb),
            style = MaterialTheme.typography.labelSmall,
            color = if (gainDb >= 0.5f) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 6.dp)
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val ratio = 1f - (offset.y / trackHeightPx).coerceIn(0f, 1f)
                        val db = ((ratio * 24f) - 12f).coerceIn(-12f, 12f)
                        onGainChange(db)
                    }
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val ratio = 1f - (change.position.y / trackHeightPx).coerceIn(0f, 1f)
                        val db = ((ratio * 24f) - 12f).coerceIn(-12f, 12f)
                        onGainChange(db)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val topPad = 8.dp.toPx()
                val bottomPad = 8.dp.toPx()
                val usableH = (size.height - topPad - bottomPad).coerceAtLeast(1f)
                val centerY = topPad + usableH / 2f

                drawLine(
                    color = trackBg,
                    start = Offset(cx, topPad),
                    end = Offset(cx, topPad + usableH),
                    strokeWidth = 5.dp.toPx(),
                    cap = StrokeCap.Round
                )

                drawLine(
                    color = Color.White.copy(alpha = 0.22f),
                    start = Offset(cx - 5.dp.toPx(), centerY),
                    end = Offset(cx + 5.dp.toPx(), centerY),
                    strokeWidth = 1.5f
                )

                val normalized = ((12f - gainDb.coerceIn(-12f, 12f)) / 24f).coerceIn(0f, 1f)
                val knobY = topPad + normalized * usableH

                drawLine(
                    color = activeColor,
                    start = Offset(cx, centerY),
                    end = Offset(cx, knobY),
                    strokeWidth = 5.dp.toPx(),
                    cap = StrokeCap.Round
                )

                drawCircle(
                    color = activeColor.copy(alpha = 0.28f),
                    radius = 9.dp.toPx(),
                    center = Offset(cx, knobY)
                )
                drawCircle(
                    color = activeColor,
                    radius = 5.5.dp.toPx(),
                    center = Offset(cx, knobY)
                )
            }
        }

        Text(
            text = frequencyLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
private fun DspMetricChip(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1
        )
    }
}
