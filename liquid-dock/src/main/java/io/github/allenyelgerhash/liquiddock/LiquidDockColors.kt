package io.github.allenyelgerhash.liquiddock

import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

/**
 * User-supplied colors for parts of the dock outside its calibrated optical material.
 *
 * @property badge Badge background color.
 * @property translucentFallback Surface tint for blur-capable devices and for a missing backdrop.
 * @property legacyFallback Surface color for devices below API 31.
 * @property content Foreground color for tab labels and the circular action icon.
 * @property badgeContent Foreground color for badge text.
 */
@Immutable
public data class LiquidDockColors(
    public val badge: Color,
    public val translucentFallback: Color,
    public val legacyFallback: Color,
    public val content: Color = Color.White,
    public val badgeContent: Color = Color.White,
)

/** Default colors and layout clearance helpers for [LiquidDock]. */
public object LiquidDockDefaults {
    /**
     * Builds a dock palette with optional color overrides.
     *
     * @param badge Badge background color.
     * @param translucentFallback Surface tint for API 31–32 and for a missing backdrop on API 33+.
     * @param legacyFallback Surface color for API 26–30.
     * @param content Foreground color for tab labels and the circular action icon.
     * @param badgeContent Foreground color for badge text.
     */
    public fun colors(
        badge: Color = Color(0xFFFE2C55),
        translucentFallback: Color = Color.Black.copy(alpha = 0.24f),
        legacyFallback: Color = Color(0xFF373737).copy(alpha = 0.92f),
        content: Color = Color.White,
        badgeContent: Color = Color.White,
    ): LiquidDockColors = LiquidDockColors(
        badge = badge,
        translucentFallback = translucentFallback,
        legacyFallback = legacyFallback,
        content = content,
        badgeContent = badgeContent,
    )

    /**
     * Total vertical height occupied by the dock's optical envelope and standard bottom gap
     * at the given available [stripWidth].
     */
    public fun occupiedHeight(stripWidth: Dp): Dp = dockOccupiedHeight(stripWidth)

    /**
     * Recommended bottom content padding so scrollable host content clears the dock, its raised
     * lens overhang, and its floating shadow at the given available [stripWidth].
     */
    public fun contentClearance(stripWidth: Dp): Dp = dockClear(stripWidth)
}

internal fun dockContainerColor(colors: LiquidDockColors = LiquidDockDefaults.colors()): Color =
    if (Build.VERSION.SDK_INT >= 31) colors.translucentFallback else colors.legacyFallback
