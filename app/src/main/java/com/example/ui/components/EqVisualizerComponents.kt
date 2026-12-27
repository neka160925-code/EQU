package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitDragOrCancellation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.model.EQ_FREQUENCY_LABELS
import com.example.dsp.AudioDspManager
import com.example.dsp.DspTelemetry
import com.example.dsp.LimiterLedZone
import com.example.dsp.SpectrumMeterState
import com.example.service.BassAiEngineHub
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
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

/**
 * Isolated live RTA spectrum layer: collects [spectrumFlow] inside its own scope and reads
 * [State.value] strictly inside [Canvas.onDraw] with [Modifier.graphicsLayer] so high-frequency
 * Visualizer frames invalidate ONLY the GPU draw layer without recomposing parent UI or sliders.
 */
@Composable
private fun RtaSpectrumCanvasLayer(
    spectrumFlow: StateFlow<SpectrumMeterState>,
    smartStereoActive: Boolean,
    dynamicBassColor: Color,
    secondaryColor: Color,
    primaryColor: Color,
    modifier: Modifier = Modifier
) {
    val spectrumState: State<SpectrumMeterState> = spectrumFlow.collectAsStateWithLifecycle()

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {}
    ) {
        val snapshot = spectrumState.value
        val fftBars = snapshot.bars
        if (!snapshot.isVisualizerActive || fftBars.isEmpty()) return@Canvas

        val w = size.width
        val h = size.height
        val barCount = fftBars.size
        val slotWidth = w / barCount.toFloat()
        val barWidth = (slotWidth * 0.64f).coerceAtLeast(2.dp.toPx())
        val gap = (slotWidth - barWidth) / 2f
        val minBarH = 3.dp.toPx()
        val capH = 2.5.dp.toPx()
        val barRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        val capRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
        val bassEnergy = snapshot.bassEnergy

        for (idx in 0 until barCount) {
            val clamped = fftBars[idx].coerceIn(0f, 1f)
            if (clamped > 0.015f) {
                val barH = (clamped * h * 0.86f).coerceAtLeast(minBarH)
                val x = idx * slotWidth + gap
                val topY = h - barH
                val isLowBar = idx <= 5
                val barAccent = when {
                    isLowBar -> dynamicBassColor
                    idx >= 15 && smartStereoActive -> secondaryColor
                    else -> primaryColor
                }
                val barAlpha = if (isLowBar) {
                    (0.26f + bassEnergy * 0.34f).coerceAtMost(0.64f)
                } else {
                    0.22f + clamped * 0.24f
                }

                // Zero-allocation bar fill (no per-bar Brush allocation in onDraw)
                drawRoundRect(
                    color = barAccent.copy(alpha = barAlpha * 0.55f),
                    topLeft = Offset(x, topY),
                    size = Size(barWidth, barH),
                    cornerRadius = barRadius
                )
                // Bright RTA peak cap
                drawRoundRect(
                    color = barAccent.copy(alpha = (barAlpha + 0.30f).coerceAtMost(0.95f)),
                    topLeft = Offset(x, topY),
                    size = Size(barWidth, capH),
                    cornerRadius = capRadius
                )
            }
        }
    }
}

/**
 * Isolated RTA permission/status badge that only recomposes when permission or active boolean
 * changes, never on per-frame FFT ticks.
 */
@Composable
private fun RtaStatusOverlay(
    spectrumFlow: StateFlow<SpectrumMeterState>,
    primaryColor: Color,
    secondaryColor: Color,
    mutedColor: Color,
    onRequestAudioPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val spectrumState = spectrumFlow.collectAsStateWithLifecycle()
    val hasPermission by remember { derivedStateOf { spectrumState.value.hasAudioPermission } }
    val isActive by remember { derivedStateOf { spectrumState.value.isVisualizerActive } }
    val isBatteryEcoPaused by remember { derivedStateOf { spectrumState.value.isBatteryEcoPaused } }

    if (isBatteryEcoPaused) {
        Surface(
            color = primaryColor.copy(alpha = 0.16f),
            shape = RoundedCornerShape(8.dp),
            modifier = modifier
                .border(1.dp, primaryColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                .testTag("rta_battery_eco_badge")
        ) {
            Text(
                text = "🌿 AHORRO <20% · RTA PAUSADO",
                style = MaterialTheme.typography.labelSmall,
                color = primaryColor,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
    } else if (!hasPermission) {
        Surface(
            color = secondaryColor.copy(alpha = 0.18f),
            shape = RoundedCornerShape(8.dp),
            modifier = modifier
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
            text = if (isActive) "RTA EN VIVO" else "RTA EN ESPERA",
            style = MaterialTheme.typography.labelSmall,
            color = if (isActive) primaryColor.copy(alpha = 0.85f) else mutedColor.copy(alpha = 0.65f),
            modifier = modifier
        )
    }
}

@Composable
fun EqResponseCurveCanvas(
    appliedBandsDb: List<Float>,
    spectrumFlow: StateFlow<SpectrumMeterState>,
    mbcLowActive: Boolean,
    subsonicFilter25HzActive: Boolean,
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

    val bassIntensity = remember(appliedBandsDb) {
        computeBassIntensity(appliedBandsDb)
    }
    val dynamicBassColor = bassReactiveAccentColor(bassIntensity)
    val effectiveActive = isEnabled && !isMomentaryBypassed

    // Reusable paths & scratch arrays (zero Path / FloatArray allocations inside onDraw)
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
    val ghostPath = remember { Path() }
    val pointY = remember { FloatArray(10) }
    val ghostY = remember { FloatArray(10) }
    val subsonicDash = remember { PathEffect.dashPathEffect(floatArrayOf(5f, 5f)) }
    val gridDash = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f)) }
    val ghostDash = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) }
    val gridFractions = remember { floatArrayOf(0.12f, 0.31f, 0.50f, 0.69f, 0.88f) }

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
                    dynamicBassColor.copy(alpha = 0.45f)
                },
                shape = RoundedCornerShape(18.dp)
            )
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        // Layer 1: Static Studio Grid & DSP Zone Guides (redraws only on config toggle)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {}
        ) {
            val w = size.width
            val h = size.height

            // Subsonic Filter Zone (<25 Hz intelligent cut or <45 Hz speaker protection)
            val subsonicWidth = w * 0.13f
            val subsonicColor = when {
                highPassSubsonicActive -> errorColor
                subsonicFilter25HzActive -> secondaryColor
                else -> primaryColor
            }
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        subsonicColor.copy(
                            alpha = when {
                                highPassSubsonicActive -> 0.24f
                                subsonicFilter25HzActive -> 0.20f
                                else -> 0.08f
                            }
                        ),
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
                pathEffect = subsonicDash
            )

            // MBC Centered Bass Zone (<120 Hz)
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

            // Smart Stereo Aperture Zone (2 kHz - 8 kHz)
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

            // Horizontal Studio Grid (+12, +6, 0, -6, -12 dB)
            for (idx in gridFractions.indices) {
                val y = h * gridFractions[idx]
                drawLine(
                    color = if (idx == 2) outlineColor else outlineColor.copy(alpha = 0.32f),
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = if (idx == 2) 1.5f else 1f,
                    pathEffect = if (idx == 2) null else gridDash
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
        }

        // Layer 2: Dedicated Zero-Recomposition Live FFT Spectrum Canvas
        RtaSpectrumCanvasLayer(
            spectrumFlow = spectrumFlow,
            smartStereoActive = smartStereoActive,
            dynamicBassColor = dynamicBassColor,
            secondaryColor = secondaryColor,
            primaryColor = primaryColor
        )

        // Layer 3: Smooth Bezier EQ Response Curve (zero object allocations in onDraw)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {}
        ) {
            val w = size.width
            val h = size.height
            val stepX = w / 9f
            val topPad = h * 0.12f
            val spanY = h * 0.76f

            for (idx in 0 until 10) {
                val rawDb = if (idx < appliedBandsDb.size) appliedBandsDb[idx] else 0f
                val displayDb = if (effectiveActive) rawDb.coerceIn(-12f, 12f) else 0f
                pointY[idx] = topPad + ((12f - displayDb) / 24f) * spanY
                if (isMomentaryBypassed) {
                    ghostY[idx] = topPad + ((12f - rawDb.coerceIn(-12f, 12f)) / 24f) * spanY
                }
            }

            if (isMomentaryBypassed) {
                ghostPath.reset()
                ghostPath.moveTo(0f, ghostY[0])
                for (i in 0 until 9) {
                    val x0 = i * stepX
                    val x1 = (i + 1) * stepX
                    val cx = (x0 + x1) * 0.5f
                    ghostPath.cubicTo(cx, ghostY[i], cx, ghostY[i + 1], x1, ghostY[i + 1])
                }
                drawPath(
                    path = ghostPath,
                    color = mutedColor.copy(alpha = 0.35f),
                    style = Stroke(width = 2f, pathEffect = ghostDash)
                )
            }

            linePath.reset()
            linePath.moveTo(0f, pointY[0])
            for (i in 0 until 9) {
                val x0 = i * stepX
                val x1 = (i + 1) * stepX
                val cx = (x0 + x1) * 0.5f
                linePath.cubicTo(cx, pointY[i], cx, pointY[i + 1], x1, pointY[i + 1])
            }

            fillPath.reset()
            fillPath.addPath(linePath)
            fillPath.lineTo(9f * stepX, h)
            fillPath.lineTo(0f, h)
            fillPath.close()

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

            for (idx in 0 until 10) {
                val nodeColor = when {
                    !effectiveActive -> mutedColor
                    idx <= 2 -> dynamicBassColor
                    else -> secondaryColor
                }
                val center = Offset(idx * stepX, pointY[idx])
                drawCircle(color = surfaceLow, radius = 6.5f, center = center)
                drawCircle(color = nodeColor, radius = 4f, center = center)
            }
        }

        // Top-Left Subsonic Zone Badge
        val subsonicBadgeColor = when {
            highPassSubsonicActive -> errorColor
            subsonicFilter25HzActive -> secondaryColor
            else -> primaryColor
        }
        Surface(
            color = subsonicBadgeColor.copy(alpha = 0.16f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.align(Alignment.TopStart)
        ) {
            Text(
                text = when {
                    highPassSubsonicActive -> "SUBSÓNICO <45 Hz CORTE"
                    subsonicFilter25HzActive -> "FILTRO <25 Hz ACTIVO"
                    else -> "BAJOS <120 Hz MONO"
                },
                style = MaterialTheme.typography.labelSmall,
                color = subsonicBadgeColor,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        // Top-Right Status Badge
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

        // Bottom-Right Live Spectrum Activation Pill / Status (isolated scope)
        RtaStatusOverlay(
            spectrumFlow = spectrumFlow,
            primaryColor = primaryColor,
            secondaryColor = secondaryColor,
            mutedColor = mutedColor,
            onRequestAudioPermission = onRequestAudioPermission,
            modifier = Modifier.align(Alignment.BottomEnd)
        )

        Text(
            text = "-12 dB",
            style = MaterialTheme.typography.labelSmall,
            color = mutedColor.copy(alpha = 0.65f),
            modifier = Modifier.align(Alignment.BottomStart)
        )
    }
}

/**
 * Isolated 16-segment Limiter GR LED Canvas: reads deferred [spectrumStateProvider] exclusively
 * inside [Canvas.onDraw] with [Modifier.graphicsLayer] so LED updates never trigger recomposition.
 *
 * Scale: 0.0 dB .. 8.0 dB (0.5 dB per LED):
 * - Segments 0..5  (0.0 .. 3.0 dB): Safe / gentle control (green)
 * - Segments 6..11 (3.0 .. 6.0 dB): Active limiting without saturation (amber/orange)
 * - Segments 12..15 (> 6.0 dB):     Sustained saturation zone (red)
 * - Bypassed: 0 active LEDs & no peak-hold immediately.
 */
@Composable
private fun LimiterLedSegmentsCanvas(
    spectrumStateProvider: () -> SpectrumMeterState,
    isBypassed: Boolean,
    safeColor: Color,
    warnColor: Color,
    clipColor: Color,
    inactiveLed: Color,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(14.dp)
            .graphicsLayer {}
    ) {
        val snapshot = spectrumStateProvider()
        val effectiveBypassed = isBypassed || snapshot.isBypassed
        val segments = 16
        val gapPx = 3.dp.toPx()
        val segW = (size.width - gapPx * (segments - 1)) / segments
        val grNorm = if (effectiveBypassed) 0f else (snapshot.gainReductionDb / 8f).coerceIn(0f, 1f)
        val peakNorm = if (effectiveBypassed) 0f else (snapshot.peakHoldGrDb / 8f).coerceIn(0f, 1f)
        val activeCount = (grNorm * segments).toInt()
        val peakIndex = ((peakNorm * segments).toInt() - 1).coerceIn(-1, segments - 1)
        val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())

        for (i in 0 until segments) {
            val segColor = when {
                i < 6 -> safeColor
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
                cornerRadius = corner
            )
        }
    }
}

@Composable
private fun LimiterGrReadoutText(
    spectrumState: State<SpectrumMeterState>,
    isBypassed: Boolean,
    statusColor: Color
) {
    val grTenths by remember(isBypassed) {
        derivedStateOf {
            val s = spectrumState.value
            if (isBypassed || s.isBypassed || !s.isVisualizerActive) {
                0
            } else {
                (s.gainReductionDb * 10f).toInt().coerceAtLeast(0)
            }
        }
    }
    Text(
        text = if (grTenths > 0) {
            String.format(Locale.US, "GR -%.1f dB", grTenths / 10f)
        } else {
            "GR 0.0 dB"
        },
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = statusColor,
        modifier = Modifier.testTag("limiter_gr_readout_text")
    )
}

@Composable
private fun LimiterDebugDiagnosticsLine(
    spectrumState: State<SpectrumMeterState>,
    telemetry: DspTelemetry
) {
    val diagText by remember(telemetry.isMomentaryBypassed, telemetry.isEnabled, telemetry.limiterCeilingDb, telemetry.inputGainDb) {
        derivedStateOf {
            val s = spectrumState.value
            val effectiveBypass = telemetry.isMomentaryBypassed || !telemetry.isEnabled || s.isBypassed
            val peakIn = if (s.isVisualizerActive) s.peakInDb else -60f
            val ceiling = telemetry.limiterCeilingDb
            val gr = if (effectiveBypass || !s.isVisualizerActive) 0f else s.gainReductionDb
            val bypassLabel = when {
                telemetry.isMomentaryBypassed -> "BYPASS"
                !telemetry.isEnabled -> "DSP_OFF"
                else -> "ON"
            }
            String.format(
                Locale.US,
                "peakIn %+.1f dB · ceil %.1f dB · gr -%.1f dB · pre %+.1f dB · %s",
                peakIn,
                ceiling,
                gr,
                telemetry.inputGainDb,
                bypassLabel
            )
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("limiter_debug_diagnostics_line")
    ) {
        Text(
            text = diagText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
        )
    }
}

/**
 * Hardware-style Limiter Gain Reduction (GR) LED Meter.
 * Collects [spectrumFlow] in its own isolated scope so the parent screen and EQ sliders never recompose.
 */
@Composable
fun LimiterGainReductionLedBar(
    spectrumFlow: StateFlow<SpectrumMeterState>,
    limiterEnabled: Boolean,
    onRequestAudioPermission: () -> Unit,
    modifier: Modifier = Modifier,
    telemetry: DspTelemetry = DspTelemetry()
) {
    val spectrumState = spectrumFlow.collectAsStateWithLifecycle()
    val liveEngineState by BassAiEngineHub.liveState.collectAsStateWithLifecycle()
    val hasAudioPermission by remember { derivedStateOf { spectrumState.value.hasAudioPermission } }
    val isVisualizerActive by remember { derivedStateOf { spectrumState.value.isVisualizerActive } }
    val isBatteryEcoPaused by remember { derivedStateOf { spectrumState.value.isBatteryEcoPaused } }
    val limiterZone by remember { derivedStateOf { spectrumState.value.limiterZone } }
    val spectrumBypassed by remember { derivedStateOf { spectrumState.value.isBypassed } }

    val effectiveBypassed = telemetry.isMomentaryBypassed || !telemetry.isEnabled || spectrumBypassed
    val showDebug = liveEngineState.showLimiterDebugDiagnostics

    val safeColor = MaterialTheme.colorScheme.primary
    val warnColor = MaterialTheme.colorScheme.tertiary
    val clipColor = MaterialTheme.colorScheme.error
    val inactiveLed = MaterialTheme.colorScheme.surfaceContainerHighest
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    val statusColor by animateColorAsState(
        targetValue = when {
            effectiveBypassed -> mutedColor
            isBatteryEcoPaused -> safeColor
            !hasAudioPermission || !isVisualizerActive -> mutedColor
            limiterZone == LimiterLedZone.CLIP_WARNING -> clipColor
            limiterZone == LimiterLedZone.LIMITING -> warnColor
            limiterZone == LimiterLedZone.SAFE -> safeColor
            else -> mutedColor
        },
        label = "limiter_led_status"
    )

    val statusLabel = when {
        telemetry.isMomentaryBypassed -> "A/B BYPASS · 0 dB"
        !telemetry.isEnabled -> "DSP APAGADO"
        isBatteryEcoPaused -> "🌿 AHORRO <20% · SOLO DSP"
        !hasAudioPermission -> "REQUIERE PERMISO"
        !isVisualizerActive -> "SIN SEÑAL"
        limiterZone == LimiterLedZone.CLIP_WARNING ->
            if (limiterEnabled) "SATURACIÓN · >6 dB" else "¡CLIPPING REAL!"
        limiterZone == LimiterLedZone.LIMITING -> "LIMITANDO"
        limiterZone == LimiterLedZone.SAFE -> "SEÑAL LIMPIA"
        else -> "EN ESPERA"
    }

    val isSustainedClip = !effectiveBypassed && limiterZone == LimiterLedZone.CLIP_WARNING

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (isSustainedClip) {
                    clipColor.copy(alpha = 0.75f)
                } else {
                    statusColor.copy(alpha = 0.35f)
                },
                shape = RoundedCornerShape(14.dp)
            )
            .then(
                if (!hasAudioPermission) {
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
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.weight(1f)
                ) {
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
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    LimiterGrReadoutText(
                        spectrumState = spectrumState,
                        isBypassed = effectiveBypassed,
                        statusColor = statusColor
                    )
                    IconButton(
                        onClick = { BassAiEngineHub.setLimiterDebugDiagnosticsEnabled(!showDebug) },
                        modifier = Modifier.testTag("limiter_debug_toggle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BugReport,
                            contentDescription = "Mostrar diagnóstico y ajuste Pre-Gain del limitador",
                            tint = if (showDebug) MaterialTheme.colorScheme.secondary else mutedColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            LimiterLedSegmentsCanvas(
                spectrumStateProvider = { spectrumState.value },
                isBypassed = effectiveBypassed,
                safeColor = safeColor,
                warnColor = warnColor,
                clipColor = clipColor,
                inactiveLed = inactiveLed
            )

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

            AnimatedVisibility(visible = showDebug) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LimiterDebugDiagnosticsLine(
                        spectrumState = spectrumState,
                        telemetry = telemetry
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = liveEngineState.autoHeadroomTrimEnabled,
                            onClick = {
                                BassAiEngineHub.setAutoHeadroomTrimEnabled(!liveEngineState.autoHeadroomTrimEnabled)
                            },
                            label = {
                                Text(
                                    text = if (liveEngineState.autoHeadroomTrimEnabled) {
                                        "Auto-Trim Headroom: ON"
                                    } else {
                                        "Auto-Trim Headroom: OFF"
                                    },
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.secondary
                            ),
                            modifier = Modifier.testTag("auto_headroom_trim_chip")
                        )

                        Text(
                            text = String.format(Locale.US, "Pre-Gain %.1f dB", liveEngineState.preGainTrimDb),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }

                    Slider(
                        value = liveEngineState.preGainTrimDb,
                        onValueChange = { raw ->
                            BassAiEngineHub.updatePreGainTrimLive(raw)
                        },
                        valueRange = AudioDspManager.PRE_GAIN_TRIM_MIN_DB..AudioDspManager.PRE_GAIN_TRIM_MAX_DB,
                        steps = 11,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.secondary,
                            activeTrackColor = MaterialTheme.colorScheme.secondary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pre_gain_trim_slider")
                    )
                }
            }
        }
    }
}

/**
 * Custom hardware-style rotary knob with 270-degree luminous progress arc,
 * machined OLED metallic dial, scroll-safe deliberate gesture activation
 * (immediate horizontal drag OR ~120 ms hold so vertical LazyColumn scroll is never hijacked),
 * lock support, and double-tap reset to 0 dB.
 */
@Composable
fun RotaryHardwareKnob(
    label: String,
    subLabel: String,
    valueDb: Float,
    isLocked: Boolean = false,
    valueRange: ClosedFloatingPointRange<Float> = -6f..12f,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    modifier: Modifier = Modifier,
    testTag: String = ""
) {
    val haptic = LocalHapticFeedback.current
    val latestValueDb by rememberUpdatedState(valueDb)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    var isActivelyDragging by remember { mutableStateOf(false) }

    val normalized = ((valueDb - valueRange.start) / (valueRange.endInclusive - valueRange.start))
        .coerceIn(0f, 1f)

    val arcColor = bassReactiveAccentColor(normalized)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val dialOuter = MaterialTheme.colorScheme.surfaceContainerHigh
    val dialInner = MaterialTheme.colorScheme.surfaceContainerLowest
    val tickColor = MaterialTheme.colorScheme.outline

    val knobGestureModifier = if (isLocked) {
        Modifier
    } else {
        Modifier.pointerInput(valueRange) {
            var lastTapTimeMs = 0L
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val pointerId = down.id
                val startPos = down.position
                val touchSlop = viewConfiguration.touchSlop
                var cancelledByScrollOrUp = false
                var engagedByHorizontal = false
                var currentVal = latestValueDb

                // Allow immediate horizontal drag OR ~120 ms hold; quick vertical swipes yield to LazyColumn scroll
                withTimeoutOrNull(120L) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) {
                            val now = System.currentTimeMillis()
                            if (now - lastTapTimeMs <= 320L) {
                                lastTapTimeMs = 0L
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                latestOnValueChange(0f)
                                latestOnFinished()
                            } else {
                                lastTapTimeMs = now
                            }
                            cancelledByScrollOrUp = true
                            break
                        }
                        val dx = change.position.x - startPos.x
                        val dy = change.position.y - startPos.y
                        if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.2f) {
                            engagedByHorizontal = true
                            val delta = change.positionChange()
                            change.consume()
                            val deltaDb = (delta.x - delta.y) * 0.08f
                            currentVal = (currentVal + deltaDb).coerceIn(valueRange.start, valueRange.endInclusive)
                            latestOnValueChange(currentVal)
                            break
                        }
                        if (abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                            // Vertical scroll intent -> do NOT consume, yield to parent LazyColumn
                            cancelledByScrollOrUp = true
                            break
                        }
                    }
                }

                if (cancelledByScrollOrUp) return@awaitEachGesture

                isActivelyDragging = true
                if (!engagedByHorizontal) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                try {
                    var activeId = pointerId
                    while (true) {
                        val dragChange = awaitDragOrCancellation(activeId) ?: break
                        val delta = dragChange.positionChange()
                        dragChange.consume()
                        activeId = dragChange.id
                        // Natural intuitive direction: right (+x) or up (-y) increases dB clockwise;
                        // left (-x) or down (+y) decreases dB counter-clockwise.
                        val deltaDb = (delta.x - delta.y) * 0.08f
                        currentVal = (currentVal + deltaDb).coerceIn(valueRange.start, valueRange.endInclusive)
                        latestOnValueChange(currentVal)
                    }
                } finally {
                    isActivelyDragging = false
                    latestOnFinished()
                }
            }
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(110.dp)
                .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
                .then(knobGestureModifier),
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (isLocked) 0.78f else 1f
                        scaleX = if (isActivelyDragging) 1.04f else 1f
                        scaleY = if (isActivelyDragging) 1.04f else 1f
                    }
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val outerRadius = (size.minDimension / 2f) - 6.dp.toPx()
                val arcRadius = outerRadius - 4.dp.toPx()
                val startAngle = 135f
                val maxSweep = 270f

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

                drawArc(
                    color = trackColor,
                    startAngle = startAngle,
                    sweepAngle = maxSweep,
                    useCenter = false,
                    topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                    size = Size(arcRadius * 2f, arcRadius * 2f),
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                )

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
 * Compact tactile A/B Bypass pill designed for the Studio TopAppBar next to the title.
 * Supports BOTH:
 * - Press & hold (>= 280 ms): momentary bypass while finger is held down, restoring EQ on release.
 * - Quick tap (< 280 ms): toggles A/B Bypass ON/OFF without losing the configured EQ curve.
 */
@Composable
fun TopBarAbBypassButton(
    isBypassed: Boolean,
    onBypassChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val latestIsBypassed by rememberUpdatedState(isBypassed)
    val latestOnBypass by rememberUpdatedState(onBypassChanged)

    val bgColor by animateColorAsState(
        targetValue = if (isBypassed) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "topbar_ab_bg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isBypassed) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)
        },
        label = "topbar_ab_border"
    )
    val contentColor = if (isBypassed) {
        MaterialTheme.colorScheme.tertiary
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val downTimeMs = System.currentTimeMillis()
                    val wasBypassed = latestIsBypassed
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (!wasBypassed) {
                        latestOnBypass(true)
                    }
                    waitForUpOrCancellation()
                    val heldMs = System.currentTimeMillis() - downTimeMs
                    if (heldMs >= 280L) {
                        // Momentary hold release -> restore EQ
                        latestOnBypass(false)
                    } else if (wasBypassed) {
                        // Quick tap while already bypassed -> restore EQ
                        latestOnBypass(false)
                    }
                    // Quick tap while not bypassed -> keep bypass latched ON
                }
            }
            .testTag("topbar_ab_bypass_button"),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .border(1.2.dp, borderColor, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.CompareArrows,
                contentDescription = "A/B Bypass comparar audio original sin ecualización",
                tint = contentColor,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = if (isBypassed) "SIN EQ" else "A/B Bypass",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

@Composable
fun TenBandEqualizerDeck(
    userBandsDb: List<Float>,
    telemetry: DspTelemetry,
    spectrumFlow: StateFlow<SpectrumMeterState>,
    limiterEnabled: Boolean,
    extraBassDb: Float,
    stereoWidthPercent: Float,
    smartStereoEnabled: Boolean,
    isVoiceClearActive: Boolean,
    onBandChanged: (Int, Float) -> Unit,
    onBandChangeFinished: () -> Unit,
    onSubBassKnobChanged: (Float) -> Unit,
    onPunchKnobChanged: (Float) -> Unit,
    onKnobChangeFinished: () -> Unit,
    onExtraBassChanged: (Float) -> Unit,
    onExtraBassChangeFinished: (Float) -> Unit,
    onStereoWidthChanged: (Float) -> Unit,
    onStereoWidthChangeFinished: (Float) -> Unit,
    onRequestAudioPermission: () -> Unit,
    onResetFlat: () -> Unit,
    onSavePresetClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bassIntensity = remember(telemetry.appliedBandsDb) {
        computeBassIntensity(telemetry.appliedBandsDb)
    }
    val dynamicBorder = bassReactiveAccentColor(bassIntensity)

    // Local slider drag state prevents DataStore roundtrip jitter during continuous drag
    var localExtraBass by remember { mutableFloatStateOf(extraBassDb) }
    var isDraggingExtraBass by remember { mutableStateOf(false) }
    LaunchedEffect(extraBassDb) {
        if (!isDraggingExtraBass) {
            localExtraBass = extraBassDb
        }
    }

    var localStereoWidth by remember { mutableFloatStateOf(stereoWidthPercent) }
    var isDraggingStereoWidth by remember { mutableStateOf(false) }
    LaunchedEffect(stereoWidthPercent) {
        if (!isDraggingStereoWidth) {
            localStereoWidth = stereoWidthPercent
        }
    }

    // Lock toggle prevents accidental EQ band / knob edits while scrolling Studio
    var isControlsLocked by rememberSaveable { mutableStateOf(false) }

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
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = dynamicBorder,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Consola DSP · PreEQ 10 Bandas",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.wrapContentWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .wrapContentWidth()
                            .heightIn(min = 48.dp)
                            .testTag("save_preset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Save,
                            contentDescription = stringResource(R.string.cd_save_preset),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Guardar",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // Live Smooth Bezier Curve + Isolated Zero-Recomposition FFT Spectrum Canvas
            EqResponseCurveCanvas(
                appliedBandsDb = telemetry.appliedBandsDb,
                spectrumFlow = spectrumFlow,
                mbcLowActive = telemetry.mbcLowBandActive,
                subsonicFilter25HzActive = telemetry.subsonicFilter25HzActive,
                highPassSubsonicActive = telemetry.highPassSubsonicActive,
                smartStereoActive = telemetry.smartStereoActive,
                isEnabled = telemetry.isEnabled,
                isMomentaryBypassed = telemetry.isMomentaryBypassed,
                onRequestAudioPermission = onRequestAudioPermission
            )

            // Isolated Hardware Limiter Gain Reduction LED Meter
            LimiterGainReductionLedBar(
                spectrumFlow = spectrumFlow,
                limiterEnabled = limiterEnabled,
                onRequestAudioPermission = onRequestAudioPermission,
                telemetry = telemetry
            )

            val quickResetHaptic = LocalHapticFeedback.current
            var showFlatConfirmed by remember { mutableStateOf(false) }
            LaunchedEffect(showFlatConfirmed) {
                if (showFlatConfirmed) {
                    delay(2_000L)
                    showFlatConfirmed = false
                }
            }

            // Scroll-Safe Controls Header: Title + Quick "🔄 Plano" + Lock Chip ("🔒 Bloqueado / 🔓 Editar EQ")
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = if (isControlsLocked) {
                            "Perillas y 10 Bandas bloqueadas"
                        } else {
                            "Perillas y 10 Bandas (Scroll seguro)"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isControlsLocked) {
                            "Desliza la pantalla libremente sin mover ningún dB"
                        } else {
                            "Mantén 120 ms en una banda (o arrastra horizontal en perillas) para ajustar"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val flatBg = if (showFlatConfirmed) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                    val flatContent = if (showFlatConfirmed) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                    val flatBorder = if (showFlatConfirmed) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
                    }

                    Surface(
                        color = flatBg,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .border(1.dp, flatBorder, RoundedCornerShape(12.dp))
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                quickResetHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onResetFlat()
                                showFlatConfirmed = true
                            }
                            .testTag("quick_reset_flat_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = if (showFlatConfirmed) "✓ Plano 0.0 dB" else "🔄 Plano",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = flatContent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    val lockChipBg = if (isControlsLocked) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                    }
                    val lockChipContent = if (isControlsLocked) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                    Surface(
                        color = lockChipBg,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .border(1.dp, lockChipContent.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { isControlsLocked = !isControlsLocked }
                            .testTag("eq_controls_lock_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = if (isControlsLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                contentDescription = if (isControlsLocked) {
                                    "Controles bloqueados para scroll, toca para editar EQ"
                                } else {
                                    "Edición de EQ activa, toca para bloquear controles"
                                },
                                tint = lockChipContent,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isControlsLocked) "🔒 Bloqueado" else "🔓 Editar EQ",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = lockChipContent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            // Hardware Rotary Knobs Deck: Sub-Bass (31-62Hz) & Punch (125Hz)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        if (isControlsLocked) {
                            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.42f)
                        } else {
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                        },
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
                        isLocked = isControlsLocked,
                        onValueChange = onSubBassKnobChanged,
                        onValueChangeFinished = onKnobChangeFinished,
                        testTag = "knob_subbass"
                    )
                    RotaryHardwareKnob(
                        label = "Punch",
                        subLabel = "125 Hz",
                        valueDb = userBandsDb.getOrElse(2) { 0f },
                        isLocked = isControlsLocked,
                        onValueChange = onPunchKnobChanged,
                        onValueChangeFinished = onKnobChangeFinished,
                        testTag = "knob_punch"
                    )
                }
            }

            // DSP Safety Telemetry Strip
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
                    value = if (telemetry.smartStereoActive) "${telemetry.stereoWidthPercent}%" else "MONO",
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

            // Interactive 10-Band Vertical Faders (Scroll-Safe 120ms deliberate hold + Lockable)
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
                        isLocked = isControlsLocked,
                        onGainChange = { newVal -> onBandChanged(index, newVal) },
                        onGainChangeFinished = onBandChangeFinished,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag("eq_band_$index")
                    )
                }
            }

            // Extra Bass Boost Slider (instant in-memory DSP update + debounced/on-release persistence)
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
                            text = String.format(Locale.US, "+%.1f dB", localExtraBass),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = dynamicBorder,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Slider(
                    value = localExtraBass,
                    onValueChange = { newVal ->
                        isDraggingExtraBass = true
                        localExtraBass = newVal
                        onExtraBassChanged(newVal)
                    },
                    onValueChangeFinished = {
                        isDraggingExtraBass = false
                        onExtraBassChangeFinished(localExtraBass)
                    },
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

            // 3D Soundstage Stereo Width Slider (opens 2–8 kHz on headphones while locking <120 Hz bass centered)
            val stereoAccent = MaterialTheme.colorScheme.secondary
            val stereoBadgeLabel = when {
                isVoiceClearActive -> "VOZ MONO"
                !telemetry.isHeadphoneOutput -> "SOLO AUDÍFONOS"
                !smartStereoEnabled -> "OFF"
                else -> "${localStereoWidth.toInt()}%"
            }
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "🎧 Amplitud Estéreo",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Escena 3D (2–8 kHz) · Subgraves <120 Hz intactos",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        color = if (smartStereoEnabled && !isVoiceClearActive && telemetry.isHeadphoneOutput) {
                            stereoAccent.copy(alpha = 0.18f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = stereoBadgeLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (smartStereoEnabled && !isVoiceClearActive && telemetry.isHeadphoneOutput) {
                                stereoAccent
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Slider(
                    value = localStereoWidth,
                    onValueChange = { newVal ->
                        isDraggingStereoWidth = true
                        localStereoWidth = newVal
                        onStereoWidthChanged(newVal)
                    },
                    onValueChangeFinished = {
                        isDraggingStereoWidth = false
                        onStereoWidthChangeFinished(localStereoWidth)
                    },
                    valueRange = 0f..100f,
                    steps = 19,
                    enabled = smartStereoEnabled && !isVoiceClearActive,
                    colors = SliderDefaults.colors(
                        thumbColor = stereoAccent,
                        activeTrackColor = stereoAccent,
                        inactiveTrackColor = MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("stereo_width_slider")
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
    isLocked: Boolean = false,
    onGainChange: (Float) -> Unit,
    onGainChangeFinished: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val activeColor = if (isBassBand) bassAccent else MaterialTheme.colorScheme.secondary
    val trackBg = MaterialTheme.colorScheme.surfaceContainerHighest
    var trackHeightPx by remember { mutableFloatStateOf(1f) }
    var isActivelyDragging by remember { mutableStateOf(false) }
    val latestOnGainChange by rememberUpdatedState(onGainChange)
    val latestOnFinished by rememberUpdatedState(onGainChangeFinished)

    val faderGestureModifier = if (isLocked) {
        Modifier
    } else {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val pointerId = down.id
                val startPos = down.position
                val touchSlop = viewConfiguration.touchSlop
                var cancelledByScrollOrUp = false

                // Require ~120 ms steady press before engaging vertical band adjustment so fast
                // vertical scrolling always moves the parent LazyColumn cleanly without accidental edits.
                withTimeoutOrNull(120L) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) {
                            cancelledByScrollOrUp = true
                            break
                        }
                        val dist = (change.position - startPos).getDistance()
                        if (dist > touchSlop) {
                            // User is scrolling -> do NOT consume, yield to LazyColumn
                            cancelledByScrollOrUp = true
                            break
                        }
                    }
                }

                if (cancelledByScrollOrUp) return@awaitEachGesture

                isActivelyDragging = true
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                try {
                    val initialRatio = 1f - (startPos.y / trackHeightPx).coerceIn(0f, 1f)
                    latestOnGainChange(((initialRatio * 24f) - 12f).coerceIn(-12f, 12f))

                    var activeId = pointerId
                    while (true) {
                        val dragChange = awaitDragOrCancellation(activeId) ?: break
                        dragChange.consume()
                        activeId = dragChange.id
                        val ratio = 1f - (dragChange.position.y / trackHeightPx).coerceIn(0f, 1f)
                        val db = ((ratio * 24f) - 12f).coerceIn(-12f, 12f)
                        latestOnGainChange(db)
                    }
                } finally {
                    isActivelyDragging = false
                    latestOnFinished()
                }
            }
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = String.format(Locale.US, "%+.0f", gainDb),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (isActivelyDragging) FontWeight.Bold else FontWeight.Normal,
            color = when {
                isActivelyDragging -> activeColor
                gainDb >= 0.5f -> activeColor
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.Center,
            maxLines = 1
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 6.dp)
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
                .then(faderGestureModifier),
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (isLocked) 0.72f else 1f
                    }
            ) {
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
                    color = activeColor.copy(alpha = if (isActivelyDragging) 0.45f else 0.28f),
                    radius = if (isActivelyDragging) 12.dp.toPx() else 9.dp.toPx(),
                    center = Offset(cx, knobY)
                )
                drawCircle(
                    color = activeColor,
                    radius = if (isActivelyDragging) 6.5.dp.toPx() else 5.5.dp.toPx(),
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

/**
 * Compact 10-band mini EQ sparkline for visually inspecting AI-adapted curves on recent tracks.
 */
@Composable
fun MiniEqCurveSparkline(
    bandsDb: List<Float>,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val bgColor = MaterialTheme.colorScheme.surfaceContainerLowest
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)

    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
    ) {
        val padX = 5.dp.toPx()
        val padY = 4.dp.toPx()
        val w = (size.width - padX * 2f).coerceAtLeast(1f)
        val h = (size.height - padY * 2f).coerceAtLeast(1f)
        val midY = padY + h / 2f

        // 0 dB center reference
        drawLine(
            color = gridColor,
            start = Offset(padX, midY),
            end = Offset(padX + w, midY),
            strokeWidth = 1f
        )

        val safeBands = if (bandsDb.size == 10) {
            bandsDb
        } else {
            List(10) { idx -> bandsDb.getOrElse(idx) { 0f } }
        }
        val pts = safeBands.mapIndexed { idx, db ->
            val x = padX + (idx / 9f) * w
            val norm = ((12f - db.coerceIn(-12f, 12f)) / 24f).coerceIn(0f, 1f)
            Offset(x, padY + norm * h)
        }

        val curve = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            for (i in 0 until pts.size - 1) {
                val p0 = pts[i]
                val p1 = pts[i + 1]
                val ctrlX = (p0.x + p1.x) / 2f
                cubicTo(ctrlX, p0.y, ctrlX, p1.y, p1.x, p1.y)
            }
        }
        val fill = Path().apply {
            addPath(curve)
            lineTo(pts.last().x, midY)
            lineTo(pts.first().x, midY)
            close()
        }

        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                colors = listOf(accentColor.copy(alpha = 0.34f), accentColor.copy(alpha = 0.04f)),
                startY = padY,
                endY = padY + h
            )
        )
        drawPath(
            path = curve,
            color = accentColor,
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}
