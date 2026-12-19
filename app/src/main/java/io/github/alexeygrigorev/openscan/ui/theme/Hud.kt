package io.github.alexeygrigorev.openscan.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Faint cyan grid behind a screen, like the HUD reference. */
fun Modifier.hudGrid(step: Dp = 26.dp, color: Color = NyxColors.Cyan.copy(alpha = 0.05f)): Modifier =
    background(NyxColors.Ground).drawBehind {
        val s = step.toPx()
        var x = 0f
        while (x < size.width) {
            drawLine(color, Offset(x, 0f), Offset(x, size.height), 1f)
            x += s
        }
        var y = 0f
        while (y < size.height) {
            drawLine(color, Offset(0f, y), Offset(size.width, y), 1f)
            y += s
        }
    }

/** HUD panel: one cut corner, thin border, tinted fill. */
fun Modifier.hudPanel(
    border: Color = NyxColors.Line,
    fill: Color = NyxColors.Panel,
    cut: Dp = 14.dp,
): Modifier {
    val shape = CutCornerShape(topEnd = cut)
    return background(fill, shape).border(1.dp, border, shape)
}

/** Flat-sided hexagon (points left and right), for the Scan and shutter buttons. */
object HexagonShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.25f, 0f)
            lineTo(w * 0.75f, 0f)
            lineTo(w, h / 2f)
            lineTo(w * 0.75f, h)
            lineTo(w * 0.25f, h)
            lineTo(0f, h / 2f)
            close()
        }
        return Outline.Generic(p)
    }
}

/** The NyxScan mark: cyan triangle with a 2x2 data block. */
@Composable
fun NyxLogo(modifier: Modifier = Modifier.size(30.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val tri = Path().apply {
            moveTo(w / 2f, h * 0.06f)
            lineTo(w * 0.96f, h * 0.94f)
            lineTo(w * 0.04f, h * 0.94f)
            close()
        }
        drawPath(tri, NyxColors.Cyan, style = Stroke(width = w * 0.07f))
        val cell = w * 0.1f
        val gap = w * 0.04f
        val x0 = w / 2f - cell - gap / 2f
        val y0 = h * 0.5f
        for (r in 0..1) for (c in 0..1) {
            drawRect(
                NyxColors.Cyan,
                topLeft = Offset(x0 + c * (cell + gap), y0 + r * (cell + gap)),
                size = Size(cell, cell),
            )
        }
    }
}

/** Small monospace HUD label, e.g. "// SEARCH DOCS". */
@Composable
fun HudLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = NyxColors.TextDim,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text,
        modifier = modifier,
        color = color,
        maxLines = maxLines,
        softWrap = maxLines > 1,
        overflow = TextOverflow.Ellipsis,
        style = TextStyle(fontFamily = JetBrainsMono, fontSize = 11.sp, letterSpacing = 1.sp),
    )
}

/** Top bar title that never wraps (narrow bars squeezed it letter by letter). */
@Composable
fun BarTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}
