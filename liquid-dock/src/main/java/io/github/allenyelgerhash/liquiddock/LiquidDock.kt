package io.github.allenyelgerhash.liquiddock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.allenyelgerhash.liquiddock.internal.LiquidBottomTab
import io.github.allenyelgerhash.liquiddock.internal.LiquidBottomTabs
import io.github.allenyelgerhash.liquiddock.internal.LiquidButton
import com.kyant.backdrop.Backdrop

private val DockTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    ),
)

/**
 * A labeled dock slot with an optional count badge.
 *
 * @property label The visible tab label.
 * @property badgeCount Counts above zero are shown. Counts above 99 appear as 99+.
 */
@Immutable
public data class LiquidDockTab(public val label: String, public val badgeCount: Int = 0)

/**
 * Displays the responsive LiquidDock over the provided page backdrop.
 *
 * Four tabs are calibrated. Three and five tabs are experimental and their proportions
 * are uncalibrated. API 33+ supports the full optical treatment.
 *
 * @param backdrop Live background captured by the caller, or null for a tinted dock.
 * @param tabs Slot labels and optional badges, in display order.
 * @param selectedIndex Currently selected slot, owned by the caller.
 * @param onSelect Receives new selections, including a slot reached after a drag hover.
 * @param modifier Modifier applied to the centered dock container.
 * @param actionIcon Optional icon for the separate circular action.
 * @param actionLabel Accessibility label for the action icon.
 * @param onAction Optional action callback. An icon and callback are both required to show the button.
 * @param colors Foreground, badge, and fallback surface colors.
 * @param hapticFeedbackEnabled Whether tab selection changes emit subtle haptic feedback.
 */
@Composable
public fun LiquidDock(
    backdrop: Backdrop?,
    tabs: List<LiquidDockTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    actionIcon: ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    colors: LiquidDockColors = LiquidDockDefaults.colors(),
    hapticFeedbackEnabled: Boolean = true,
) {
    require(tabs.size in 3..5) { "LiquidDock accepts three to five tabs." }
    require(selectedIndex in tabs.indices) { "selectedIndex must refer to an existing tab." }
    val supportedBackdrop = backdrop?.takeIf { android.os.Build.VERSION.SDK_INT >= 31 }
    val hasAction = actionIcon != null && onAction != null
    val haptic = LocalHapticFeedback.current
    val handleSelect: (Int) -> Unit = { index ->
        if (hapticFeedbackEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        onSelect(index)
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val geometry = dockGeometry(maxWidth, hasAction = hasAction)
        val density = LocalDensity.current
        val foreground = colors.content
        val surfaceColor = dockContainerColor(colors)
        val labelFontSize = with(density) { (geometry.height * 0.228f).toSp() }
        val labelLineHeight = with(density) { (geometry.height * 0.375f).toSp() }
        val badgeFontSize = with(density) { (geometry.height * 0.18f).toSp() }
        val badgeLineHeight = with(density) { (geometry.height * 0.215f).toSp() }
        // Subtle ambient halo keeps white labels crisp when the raised lens crosses pure light pages,
        // while staying virtually imperceptible over dark/colorful video feeds.
        val labelStyle = DockTextStyle.copy(
            lineHeight = labelLineHeight,
            shadow = Shadow(
                color = Color.Black.copy(alpha = 0.16f),
                offset = Offset(0f, 0.5f),
                blurRadius = 2.2f,
            ),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(geometry.actionGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidBottomTabs(
                selectedTabIndex = { selectedIndex },
                onTabSelected = handleSelect,
                backdrop = supportedBackdrop,
                tabsCount = tabs.size,
                geometry = geometry,
                modifier = Modifier.width(geometry.bodyWidth),
                surfaceColor = surfaceColor,
            ) {
                tabs.forEachIndexed { index, tab ->
                    LiquidBottomTab(
                        onClick = { if (selectedIndex != index) handleSelect(index) },
                        modifier = Modifier.semantics { selected = selectedIndex == index },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = tab.label,
                                color = foreground,
                                fontSize = labelFontSize,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = labelStyle,
                            )
                            if (tab.badgeCount > 0) {
                                Text(
                                    text = if (tab.badgeCount > 99) "99+" else tab.badgeCount.toString(),
                                    color = colors.badgeContent,
                                    fontSize = badgeFontSize,
                                    lineHeight = badgeLineHeight,
                                    fontWeight = FontWeight.SemiBold,
                                    style = DockTextStyle,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = geometry.height * 0.24f, y = -geometry.height * 0.145f)
                                        .defaultMinSize(minWidth = geometry.height * 0.295f)
                                        .background(colors.badge, CircleShape)
                                        .padding(horizontal = geometry.height * 0.062f, vertical = geometry.height * 0.018f),
                                )
                            }
                        }
                    }
                }
            }
            if (hasAction) {
                LiquidButton(
                    onClick = onAction,
                    backdrop = supportedBackdrop,
                    modifier = Modifier.size(geometry.fabSize),
                    surfaceColor = surfaceColor,
                ) {
                    Icon(
                        imageVector = actionIcon,
                        contentDescription = actionLabel,
                        tint = foreground,
                        modifier = Modifier.size(geometry.fabSize * 0.415f),
                    )
                }
            }
        }
    }
}
