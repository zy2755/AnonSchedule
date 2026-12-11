/*
 * Copyright 2025 Kyant
 * Modifications Copyright 2026 allenyelger-hash
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.allenyelgerhash.liquiddock.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

private data class ButtonTransform(
    val translationX: Float,
    val translationY: Float,
    val scaleX: Float,
    val scaleY: Float,
)

private fun computeButtonTransform(
    size: Size,
    maxDragScalePx: Float,
    pressProgress: Float,
    offset: Offset,
): ButtonTransform {
    val maxDragScale = maxDragScalePx / size.height
    val scale = lerp(1f, 1f + maxDragScale, pressProgress)
    val maxOffset = size.minDimension
    val initialDerivative = 0.05f
    val tx = maxOffset * tanh(initialDerivative * offset.x / maxOffset)
    val ty = maxOffset * tanh(initialDerivative * offset.y / maxOffset)
    val maxDim = size.maxDimension
    val offsetAngle = atan2(offset.y, offset.x)
    val sx = scale +
        maxDragScale * abs(cos(offsetAngle) * offset.x / maxDim) *
        (size.width / size.height).fastCoerceAtMost(1f)
    val sy = scale +
        maxDragScale * abs(sin(offsetAngle) * offset.y / maxDim) *
        (size.height / size.width).fastCoerceAtMost(1f)
    return ButtonTransform(tx, ty, sx, sy)
}

@Composable
internal fun LiquidButton(
    onClick: () -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    surfaceColor: Color = Color.Unspecified,
    content: @Composable RowScope.() -> Unit
) {
    val animationScope = rememberCoroutineScope()
    val rim = remember { dockRimHighlight() }
    val shadowCache = remember { DockFloatingShadowCache() }

    val interactiveHighlight = remember(animationScope) {
        InteractiveHighlight(
            animationScope = animationScope
        )
    }

    val layerBlock: GraphicsLayerScope.() -> Unit = {
        if (size.width > 0f && size.height > 0f) {
            val t = computeButtonTransform(
                size = size,
                maxDragScalePx = 4f.dp.toPx(),
                pressProgress = interactiveHighlight.pressProgress,
                offset = interactiveHighlight.offset,
            )
            translationX = t.translationX
            translationY = t.translationY
            scaleX = t.scaleX
            scaleY = t.scaleY
        }
    }

    Row(
        modifier
            .drawBehind {
                if (size.width <= 0f || size.height <= 0f) return@drawBehind
                val t = computeButtonTransform(
                    size = size,
                    maxDragScalePx = 4f.dp.toPx(),
                    pressProgress = interactiveHighlight.pressProgress,
                    offset = interactiveHighlight.offset,
                )
                shadowCache.draw(
                    scope = this,
                    cx = size.width * 0.5f + t.translationX,
                    bodyCy = size.height * 0.5f + t.translationY,
                    w = size.width * t.scaleX,
                    h = size.height * t.scaleY,
                )
            }
            .then(if (backdrop != null) {
                Modifier.drawBackdrop(
                    backdrop = backdrop,
                    shape = { Capsule() },
                    effects = {
                        dockBaseGlass(pressProgress = interactiveHighlight.pressProgress * 0.6f)
                    },
                    highlight = { rim },
                    shadow = null,
                    innerShadow = null,
                    layerBlock = layerBlock,
                    onDrawSurface = {
                        if (surfaceColor.isSpecified && android.os.Build.VERSION.SDK_INT < 33) {
                            drawRect(surfaceColor)
                            if (android.os.Build.VERSION.SDK_INT >= 31) drawRect(Color.White.copy(alpha = 0.08f))
                        }
                    }
                )
            } else {
                Modifier
                    .graphicsLayer(layerBlock)
                    .background(if (surfaceColor.isSpecified) surfaceColor else Color.DarkGray, Capsule())
            })
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .then(interactiveHighlight.modifier)
            .then(interactiveHighlight.gestureModifier),
        horizontalArrangement = Arrangement.spacedBy(8f.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}
