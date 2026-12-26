package com.example.orb

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

@Composable
fun JarvisOrbCanvas(
    snapshot: OrbSnapshot,
    modifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null
) {
    val timeSecState = remember { mutableFloatStateOf(0f) }
    val renderer = remember { SaimEyesRenderer() }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val currentRunState = androidx.compose.runtime.rememberUpdatedState(snapshot.runState)
    LaunchedEffect(lifecycleOwner) {
        var lastNs = 0L
        while (true) {
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                lastNs = 0L
                kotlinx.coroutines.delay(180L)
                continue
            }
            withFrameNanos { frameNs ->
                if (lastNs != 0L) {
                    val dt = ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.12f)
                    timeSecState.floatValue += dt
                }
                lastNs = frameNs
            }
            val frameDelayMs = if (currentRunState.value == JarvisRunState.IDLE) 72L else 32L
            kotlinx.coroutines.delay(frameDelayMs)
        }
    }

    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .aspectRatio(1f, matchHeightConstraintsFirst = true)
            .semantics { contentDescription = "SAIM Eyes ${snapshot.runState.label}" }
            .then(
                if (onTap != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onTap
                    )
                } else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val timeSec = timeSecState.floatValue
            val audioLevel = OrbStateBus.latestAudioLevel
            drawIntoCanvas { canvas ->
                renderer.draw(
                    canvas = canvas.nativeCanvas,
                    width = size.width,
                    height = size.height,
                    timeSec = timeSec,
                    snapshot = snapshot,
                    audioLevel = audioLevel,
                    pulseSpeed = 1.0f,
                    isOverlay = false
                )
            }
        }
    }
}
