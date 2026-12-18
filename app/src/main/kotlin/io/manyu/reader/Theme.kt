
package io.manyu.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap

internal val ClassicLightScheme = lightColorScheme(
    primary = Color(0xFF175B4B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBEBDC),
    onPrimaryContainer = Color(0xFF133F33),
    secondary = Color(0xFF536243),
    secondaryContainer = Color(0xFFE7EBD5),
    onSecondaryContainer = Color(0xFF303C24),
    tertiary = Color(0xFF285B8A),
    tertiaryContainer = Color(0xFFDBECFF),
    onTertiaryContainer = Color(0xFF153B62),
    onBackground = Color(0xFF202820),
    surface = Color(0xFFFDFDF8),
    onSurface = Color(0xFF202820),
    surfaceVariant = Color(0xFFE8EBE1),
    onSurfaceVariant = Color(0xFF526054),
    surfaceContainer = Color(0xFFEEF1E8),
    outline = Color(0xFF748074),
    outlineVariant = Color(0xFFD9DED4),
)

internal val ClassicDarkScheme = darkColorScheme(
    primary = Color(0xFF9BDCBA),
    onPrimary = Color(0xFF10382A),
    primaryContainer = Color(0xFF254C3D),
    onPrimaryContainer = Color(0xFFCDEAD6),
    secondary = Color(0xFFC5D4AB),
    secondaryContainer = Color(0xFF35432D),
    onSecondaryContainer = Color(0xFFDCE8C8),
    tertiary = Color(0xFFA7CFFF),
    tertiaryContainer = Color(0xFF254667),
    onTertiaryContainer = Color(0xFFD4E8FF),
    onBackground = Color(0xFFE2E9DE),
    surface = Color(0xFF1C251F),
    onSurface = Color(0xFFE2E9DE),
    surfaceVariant = Color(0xFF303C34),
    onSurfaceVariant = Color(0xFFBDC9BB),
    surfaceContainer = Color(0xFF252F28),
    outline = Color(0xFF8F9C8D),
    outlineVariant = Color(0xFF3A483E),
)

internal val LocalDarkTheme = androidx.compose.runtime.compositionLocalOf { false }

@Composable
internal fun JMTheme(
    style: UiStyle = UiStyle.Default,
    themeMode: ThemeMode = ThemeMode.System,
    content: @Composable () -> Unit,
) {
    val options = rememberOptions()
    val oled = options.flag("ui.oled")
    val dark = oled || themeMode.isDark(isSystemInDarkTheme())
    val palette = remember(style, dark) { style.colorScheme(dark) }
    val classicBackground = colorResource(R.color.manyu_window_background)
    val scheme = remember(style, palette, classicBackground, options) {
        var base = if (style == UiStyle.Classic) palette.copy(background = classicBackground) else palette
        if (oled) base = base.copy(surface = Color.Black, background = Color.Black, surfaceContainer = Color(0xff111111))
        options.text("ui.accent").takeIf { it.length == 6 }?.toLongOrNull(16)?.let {
            val color = Color(0xff000000L or it)
            base = base.copy(primary = color, onPrimary = if (color.luminance() > 0.18f) Color.Black else Color.White)
        }
        base
    }
    val density = LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(
        LocalOptions provides options,
        LocalDensity provides androidx.compose.ui.unit.Density(density.density, density.fontScale * options.number("ui.font", 100).coerceIn(80, 145) / 100f),
        LocalUiStyle provides if (options.flag("ui.lite") || oled) UiStyle.Classic else style,
        LocalDarkTheme provides dark,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = Shapes(
                small = RoundedCornerShape(if (style.isLiquid) 12.dp else 9.dp),
                medium = RoundedCornerShape(if (style.isLiquid) 18.dp else 15.dp),
                large = RoundedCornerShape(if (style.isLiquid) 24.dp else 22.dp),
            ),
            content = content,
        )
    }
}

@Composable
internal fun ManyuLogo(size: Dp) {
    val resources = LocalResources.current
    val theme = LocalContext.current.theme
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val logo = remember(resources, LocalConfiguration.current, theme, pixels) {
        // painterResource supports bitmap and vector drawables. Let Android render the adaptive icon.
        resources.getDrawable(R.mipmap.manyu_launcher, theme).toBitmap(pixels, pixels).asImageBitmap()
    }
    Image(bitmap = logo, contentDescription = null, modifier = Modifier.size(size))
}

internal enum class Symbol { Home, Grid, Calendar, Profile, Search, History, Book, Folder, Back, Forward, Clear, More, Info }

@Composable
internal fun Glyph(
    symbol: Symbol,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(24.dp)) {
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            val stroke = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                drawLine(color, Offset(x1, y1), Offset(x2, y2), 1.8f, StrokeCap.Round)
            when (symbol) {
                Symbol.Home -> {
                    drawPath(Path().apply {
                        moveTo(3f, 10f)
                        lineTo(12f, 3f)
                        lineTo(21f, 10f)
                        lineTo(21f, 20f)
                        lineTo(14.5f, 20f)
                        lineTo(14.5f, 14f)
                        lineTo(9.5f, 14f)
                        lineTo(9.5f, 20f)
                        lineTo(3f, 20f)
                        close()
                    }, color, style = stroke)
                }
                Symbol.Grid -> {
                    for (x in listOf(4f, 13f)) {
                        for (y in listOf(4f, 13f)) {
                            drawRoundRect(color, Offset(x, y), Size(7f, 7f), CornerRadius(1.2f), style = stroke)
                        }
                    }
                }
                Symbol.Calendar -> {
                    drawRoundRect(color, Offset(3.5f, 5.5f), Size(17f, 15f), CornerRadius(2.1f), style = stroke)
                    line(8f, 3f, 8f, 8f)
                    line(16f, 3f, 16f, 8f)
                    line(8.5f, 14f, 11f, 16.5f)
                    line(11f, 16.5f, 16f, 12f)
                }
                Symbol.Profile -> {
                    drawCircle(color, 3.6f, Offset(12f, 7.7f), style = stroke)
                    drawPath(Path().apply {
                        moveTo(4.3f, 20f)
                        cubicTo(4.6f, 12.9f, 19.4f, 12.9f, 19.7f, 20f)
                    }, color, style = stroke)
                }
                Symbol.Search -> {
                    drawCircle(color, 6f, Offset(10.5f, 10.5f), style = stroke)
                    line(15f, 15f, 20f, 20f)
                }
                Symbol.History -> {
                    drawCircle(color, 8.5f, Offset(12f, 12f), style = stroke)
                    line(12f, 7f, 12f, 12f)
                    line(12f, 12f, 15f, 14f)
                }
                Symbol.Book -> {
                    drawPath(Path().apply {
                        moveTo(12f, 6f)
                        cubicTo(9f, 4f, 6f, 4f, 3f, 5f)
                        lineTo(3f, 18f)
                        cubicTo(6f, 17f, 9f, 17f, 12f, 19f)
                        cubicTo(15f, 17f, 18f, 17f, 21f, 18f)
                        lineTo(21f, 5f)
                        cubicTo(18f, 4f, 15f, 4f, 12f, 6f)
                        close()
                    }, color, style = stroke)
                    line(12f, 6f, 12f, 19f)
                }
                Symbol.Folder -> {
                    drawPath(Path().apply {
                        moveTo(3f, 5f)
                        lineTo(9f, 5f)
                        lineTo(11f, 8f)
                        lineTo(21f, 8f)
                        lineTo(21f, 19f)
                        lineTo(3f, 19f)
                        close()
                    }, color, style = stroke)
                }
                Symbol.Back -> {
                    line(5f, 12f, 20f, 12f)
                    line(5f, 12f, 11f, 6f)
                    line(5f, 12f, 11f, 18f)
                }
                Symbol.Forward -> {
                    line(9f, 6f, 15f, 12f)
                    line(15f, 12f, 9f, 18f)
                }
                Symbol.Clear -> {
                    line(7f, 7f, 17f, 17f)
                    line(17f, 7f, 7f, 17f)
                }
                Symbol.More -> {
                    drawCircle(color, 1.6f, Offset(5f, 12f))
                    drawCircle(color, 1.6f, Offset(12f, 12f))
                    drawCircle(color, 1.6f, Offset(19f, 12f))
                }
                Symbol.Info -> {
                    drawCircle(color, 8.5f, Offset(12f, 12f), style = stroke)
                    drawCircle(color, 1f, Offset(12f, 8f))
                    line(12f, 11.5f, 12f, 16f)
                }
            }
        }
    }
}
