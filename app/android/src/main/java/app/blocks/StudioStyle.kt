package app.blocks

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import org.json.JSONObject

internal enum class ColorMode(val label: String) {
    System("System"), Light("Light"), Dark("Dark"),
}

internal fun ColorScheme.withCoverTint(tint: Color?): ColorScheme {
    if (tint == null) return this
    fun contrast(a: Color, b: Color): Float {
        val one = a.luminance()
        val two = b.luminance()
        return (maxOf(one, two) + 0.05f) / (minOf(one, two) + 0.05f)
    }
    val accent = lerp(primary, tint, 0.22f).takeIf {
        contrast(it, onPrimary) >= 4.5f && contrast(it, background) >= 4.5f && contrast(it, surface) >= 4.5f
    } ?: primary
    val container = lerp(primaryContainer, tint, 0.17f).takeIf {
        contrast(it, onSurface) >= 4.5f && contrast(it, onSurfaceVariant) >= 4.5f
    } ?: primaryContainer
    return copy(primary = accent, secondary = accent, primaryContainer = container, secondaryContainer = container)
}

internal data class ThemeTokens(val typeScale: Float = 1f, val radius: Float = 22f, val coverMotion: Float = 0.024f) {
    companion object {
        fun read(value: JSONObject): ThemeTokens {
            require(value.keys().asSequence().all { it in setOf("typeScale", "cornerRadiusDp", "coverMotion") })
            fun number(key: String, fallback: Float, range: ClosedFloatingPointRange<Float>): Float =
                if (!value.has(key)) fallback else ((value.get(key) as Number).toFloat()).also { require(it in range) }
            return ThemeTokens(number("typeScale", 1f, 0.92f..1.16f),
                number("cornerRadiusDp", 22f, 8f..32f), number("coverMotion", 0.024f, 0f..0.05f))
        }
    }
}

private val studioShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(17.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val studioTypography = Typography(
    headlineLarge = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, letterSpacing = (-0.9).sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 35.sp, letterSpacing = (-0.5).sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.35).sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium),
)

internal fun ThemeTokens.shapes(): Shapes = if (radius == 22f) studioShapes else Shapes(
    extraSmall = RoundedCornerShape((radius * 0.36f).dp),
    small = RoundedCornerShape((radius * 0.55f).dp),
    medium = RoundedCornerShape((radius * 0.77f).dp),
    large = RoundedCornerShape(radius.dp),
    extraLarge = RoundedCornerShape((radius * 1.45f).dp),
)

internal fun ThemeTokens.typography(): Typography {
    val base = studioTypography
    if (typeScale == 1f) return base
    fun TextUnit.scaled() = if (this == TextUnit.Unspecified) this else this * typeScale
    fun TextStyle.scaled() = copy(fontSize = fontSize.scaled(), lineHeight = lineHeight.scaled())
    return base.copy(
        headlineLarge = base.headlineLarge.scaled(),
        headlineMedium = base.headlineMedium.scaled(),
        headlineSmall = base.headlineSmall.scaled(),
        titleLarge = base.titleLarge.scaled(),
        titleMedium = base.titleMedium.scaled(),
        titleSmall = base.titleSmall.scaled(),
        bodyLarge = base.bodyLarge.scaled(),
        bodyMedium = base.bodyMedium.scaled(),
        bodySmall = base.bodySmall.scaled(),
        labelLarge = base.labelLarge.scaled(),
        labelMedium = base.labelMedium.scaled(),
        labelSmall = base.labelSmall.scaled(),
    )
}

internal enum class StudioSymbol {
    Home, Library, Queue, Downloads, Settings, Modules, Back, Open, Play, Pause, Previous, Next, Lyrics, More,
}

@Composable
internal fun Modifier.pageItem(style: PageStyle): Modifier =
    if (style == PageStyle.Compact) this else padding(vertical = 3.dp).clip(MaterialTheme.shapes.medium)

@Composable
internal fun pageItemColors(style: PageStyle, selected: Boolean = false) = ListItemDefaults.colors(
    containerColor = when {
        selected -> MaterialTheme.colorScheme.primaryContainer
        style == PageStyle.Compact -> MaterialTheme.colorScheme.background
        else -> MaterialTheme.colorScheme.surface
    },
)

@Composable
internal fun StudioIcon(
    symbol: StudioSymbol,
    modifier: Modifier = Modifier.size(22.dp),
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Canvas(modifier) {
        val scale = size.minDimension / 24f
        val origin = Offset((size.width - 24f * scale) / 2f, (size.height - 24f * scale) / 2f)
        fun point(x: Float, y: Float) = origin + Offset(x * scale, y * scale)
        fun line(x: Int, y: Int, endX: Int, endY: Int) =
            drawLine(color, point(x.toFloat(), y.toFloat()), point(endX.toFloat(), endY.toFloat()), 1.8f * scale, StrokeCap.Round)
        fun triangle(x: Int, direction: Int) {
            val a = point(x.toFloat(), 5f)
            val b = point((x + 12 * direction).toFloat(), 12f)
            val c = point(x.toFloat(), 19f)
            drawPath(Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); close() }, color)
        }
        when (symbol) {
            StudioSymbol.Home -> {
                line(3, 11, 12, 4); line(12, 4, 21, 11)
                line(6, 10, 6, 20); line(6, 20, 18, 20); line(18, 20, 18, 10)
            }
            StudioSymbol.Library -> {
                line(5, 5, 5, 19); line(9, 5, 9, 19); line(13, 5, 13, 19); line(16, 5, 20, 19)
            }
            StudioSymbol.Queue -> for (y in listOf(6, 12, 18)) {
                drawCircle(color, 1f * scale, point(4f, y.toFloat()))
                line(8, y, 20, y)
            }
            StudioSymbol.Downloads -> {
                line(12, 4, 12, 15); line(8, 11, 12, 15); line(12, 15, 16, 11); line(5, 20, 19, 20)
            }
            StudioSymbol.Settings -> {
                drawCircle(color, 6f * scale, point(12f, 12f), style = Stroke(1.8f * scale))
                drawCircle(color, 2f * scale, point(12f, 12f))
                line(12, 3, 12, 6); line(12, 18, 12, 21); line(3, 12, 6, 12); line(18, 12, 21, 12)
            }
            StudioSymbol.Modules -> for ((x, y) in listOf(5f to 5f, 13f to 5f, 5f to 13f, 13f to 13f)) {
                drawRect(color, topLeft = point(x, y), size = Size(6f * scale, 6f * scale))
            }
            StudioSymbol.Back -> {
                line(14, 5, 7, 12); line(7, 12, 14, 19)
            }
            StudioSymbol.Open -> {
                line(9, 5, 16, 12); line(16, 12, 9, 19)
            }
            StudioSymbol.Play -> triangle(7, 1)
            StudioSymbol.Pause -> for (x in listOf(7, 14)) {
                drawRect(color, point(x.toFloat(), 5f), Size(3f * scale, 14f * scale))
            }
            StudioSymbol.Previous -> { triangle(19, -1); line(5, 6, 5, 18) }
            StudioSymbol.Next -> { triangle(5, 1); line(19, 6, 19, 18) }
            StudioSymbol.Lyrics -> {
                line(4, 6, 20, 6); line(4, 12, 16, 12); line(4, 18, 12, 18)
            }
            StudioSymbol.More -> for (x in listOf(5f, 12f, 19f)) drawCircle(color, 1.5f * scale, point(x, 12f))
        }
    }
}

@Composable
internal fun StudioIconButton(
    name: String,
    symbol: StudioSymbol,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
) {
    val palette = MaterialTheme.colorScheme
    val color = if (filled) palette.onPrimary else palette.onSurface
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(50))
        .background(if (filled && enabled) palette.primary else Color.Transparent)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = name }
        .padding(10.dp), contentAlignment = Alignment.Center) {
        StudioIcon(symbol, color = if (enabled) color else palette.onSurfaceVariant.copy(alpha = 0.45f))
    }
}
