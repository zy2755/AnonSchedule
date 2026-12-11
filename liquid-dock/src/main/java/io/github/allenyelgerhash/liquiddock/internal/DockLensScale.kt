package io.github.allenyelgerhash.liquiddock.internal

import androidx.compose.ui.util.lerp
import io.github.allenyelgerhash.liquiddock.DockGeometry
import kotlin.math.abs

internal fun dockLensScaleX(scale: Float, velocity: Float, geometry: DockGeometry): Float {
    val rise = ((scale - 1f) / (geometry.pressedPillHeight / geometry.pillHeight - 1f)).coerceIn(-0.08f, 1.15f)
    val speed = (abs(velocity) / 12f).coerceIn(0f, 1f)
    return (lerp(1f, geometry.pressedWidthRatio / geometry.restWidthRatio, rise) *
        (1f + speed * geometry.maxVelocityStretch))
        // Round down before converting back to Dp so a multiply/divide round trip cannot
        // exceed the geometry's capture envelope by one floating-point ULP.
        .coerceIn(0.95f, Math.nextDown(geometry.maxPillWidth(4) / (geometry.slotWidth(4) * geometry.restWidthRatio)))
}

internal fun dockLensScaleY(scale: Float, velocity: Float, geometry: DockGeometry): Float {
    val speed = (abs(velocity) / 12f).coerceIn(0f, 1f)
    return (scale * (1f - speed * 0.118f)).coerceIn(0.95f, geometry.maxPillHeight / geometry.pillHeight)
}
