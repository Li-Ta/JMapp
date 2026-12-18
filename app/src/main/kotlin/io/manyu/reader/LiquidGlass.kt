package io.manyu.reader

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.ui.draw.blur
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * 界面风格预设：保留原「经典绿韵」，并新增 5 套高颜值「液态玻璃」搭配。
 * 每套液态玻璃均拥有独立的浅色/深色曜石配色与专属三色极光光晕。
 */
internal enum class UiStyle(
    val title: String,
    val shortTitle: String,
    val subtitle: String,
    val isLiquid: Boolean,
    val lightOrb1: Color,
    val lightOrb2: Color,
    val lightOrb3: Color,
    val darkOrb1: Color,
    val darkOrb2: Color,
    val darkOrb3: Color,
) {
    Classic(
        title = "原版经典",
        shortTitle = "经典",
        subtitle = "经典绿韵 · 原版排版",
        isLiquid = false,
        lightOrb1 = Color(0x49B7C9A2),
        lightOrb2 = Color(0x43E4D3A8),
        lightOrb3 = Color.Transparent,
        darkOrb1 = Color(0x20647A5E),
        darkOrb2 = Color(0x146C6749),
        darkOrb3 = Color.Transparent,
    ),
    Aurora(
        title = "极光翡翠",
        shortTitle = "极光",
        subtitle = "北欧琉璃 · 冰川湖青",
        isLiquid = true,
        lightOrb1 = Color(0x6A44D6B2),
        lightOrb2 = Color(0x5E58B8F5),
        lightOrb3 = Color(0x4C9EE888),
        darkOrb1 = Color(0x4C14B88E),
        darkOrb2 = Color(0x401E8CD6),
        darkOrb3 = Color(0x3458C466),
    ),
    Glacier(
        title = "冰川清透",
        shortTitle = "冰川",
        subtitle = "极简水晶 · 冰湖蔚蓝",
        isLiquid = true,
        lightOrb1 = Color(0x7056B4FF),
        lightOrb2 = Color(0x549A7CFF),
        lightOrb3 = Color(0x585CE0E8),
        darkOrb1 = Color(0x4E2278FF),
        darkOrb2 = Color(0x406846FF),
        darkOrb3 = Color(0x3C1ABED4),
    ),
    Rose(
        title = "晨露桃金",
        shortTitle = "桃金",
        subtitle = "珍珠霞粉 · 香槟杏金",
        isLiquid = true,
        lightOrb1 = Color(0x6EFF88AD),
        lightOrb2 = Color(0x62FFB87C),
        lightOrb3 = Color(0x50CEA0FF),
        darkOrb1 = Color(0x4AD43B74),
        darkOrb2 = Color(0x3CD97A42),
        darkOrb3 = Color(0x3A8844CC),
    ),
    Lavender(
        title = "暮光薰衣草",
        shortTitle = "薰衣草",
        subtitle = "梦幻紫晶 · 虹彩流光",
        isLiquid = true,
        lightOrb1 = Color(0x6E9E7AFF),
        lightOrb2 = Color(0x5C66B2FF),
        lightOrb3 = Color(0x56F294D4),
        darkOrb1 = Color(0x507D46FF),
        darkOrb2 = Color(0x40347BFF),
        darkOrb3 = Color(0x3CD45AA8),
    ),
    Amber(
        title = "黑曜鎏金",
        shortTitle = "黑曜",
        subtitle = "暖玉琉璃 · 琥珀古铜",
        isLiquid = true,
        lightOrb1 = Color(0x6AF5B85B),
        lightOrb2 = Color(0x5AFFA070),
        lightOrb3 = Color(0x56FFE28A),
        darkOrb1 = Color(0x4AD48A28),
        darkOrb2 = Color(0x3CB85224),
        darkOrb3 = Color(0x38E6B44C),
    );

    fun colorScheme(dark: Boolean): ColorScheme = when (this) {
        Classic -> if (dark) ClassicDarkScheme else ClassicLightScheme
        Aurora -> if (dark) darkColorScheme(
            primary = Color(0xFF5AD8BC), onPrimary = Color(0xFF051C17),
            primaryContainer = Color(0xFF143830), onPrimaryContainer = Color(0xFFD6F7EE),
            secondary = Color(0xFF88CFC0), secondaryContainer = Color(0xFF1A3631), onSecondaryContainer = Color(0xFFD0F0E8),
            tertiary = Color(0xFF7EC8FA), tertiaryContainer = Color(0xFF16324A), onTertiaryContainer = Color(0xFFD5EEFF),
            background = Color(0xFF071411), onBackground = Color(0xFFEEFAF6),
            surface = Color(0xFF10221D), onSurface = Color(0xFFEEFAF6),
            surfaceVariant = Color(0xFF1A332C), onSurfaceVariant = Color(0xFF98BFB4),
            surfaceContainer = Color(0xFF142923), outline = Color(0xFF476B61), outlineVariant = Color(0xFF23423A),
        ) else lightColorScheme(
            primary = Color(0xFF0B7A68), onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFD3F0E9), onPrimaryContainer = Color(0xFF073B32),
            secondary = Color(0xFF2D6A61), secondaryContainer = Color(0xFFDCEEE9), onSecondaryContainer = Color(0xFF143832),
            tertiary = Color(0xFF1B6496), tertiaryContainer = Color(0xFFD6EBFC), onTertiaryContainer = Color(0xFF0B3554),
            background = Color(0xFFEAF5F1), onBackground = Color(0xFF0E241E),
            surface = Color(0xFFF7FCFA), onSurface = Color(0xFF0E241E),
            surfaceVariant = Color(0xFFD9EBE5), onSurfaceVariant = Color(0xFF3D5E55),
            surfaceContainer = Color(0xFFE2F1EC), outline = Color(0xFF6B8F85), outlineVariant = Color(0xFFC0DBD2),
        )
        Glacier -> if (dark) darkColorScheme(
            primary = Color(0xFF66B3FF), onPrimary = Color(0xFF061529),
            primaryContainer = Color(0xFF162E4E), onPrimaryContainer = Color(0xFFD8ECFF),
            secondary = Color(0xFF9AC2EE), secondaryContainer = Color(0xFF1B2E45), onSecondaryContainer = Color(0xFFD6E7FA),
            tertiary = Color(0xFF9FA8FF), tertiaryContainer = Color(0xFF222952), onTertiaryContainer = Color(0xFFE0E3FF),
            background = Color(0xFF08101C), onBackground = Color(0xFFF2F7FF),
            surface = Color(0xFF111C2E), onSurface = Color(0xFFF2F7FF),
            surfaceVariant = Color(0xFF1B2B45), onSurfaceVariant = Color(0xFF9EB4D0),
            surfaceContainer = Color(0xFF152236), outline = Color(0xFF4B6282), outlineVariant = Color(0xFF243652),
        ) else lightColorScheme(
            primary = Color(0xFF1565D8), onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFDCEBFF), onPrimaryContainer = Color(0xFF082E66),
            secondary = Color(0xFF3A5F8F), secondaryContainer = Color(0xFFE1EBF8), onSecondaryContainer = Color(0xFF142E52),
            tertiary = Color(0xFF4C55B8), tertiaryContainer = Color(0xFFE3E6FF), onTertiaryContainer = Color(0xFF1D2466),
            background = Color(0xFFEBF2FA), onBackground = Color(0xFF0E1B2A),
            surface = Color(0xFFF8FBFF), onSurface = Color(0xFF0E1B2A),
            surfaceVariant = Color(0xFFDDE8F6), onSurfaceVariant = Color(0xFF42546B),
            surfaceContainer = Color(0xFFE5EEF8), outline = Color(0xFF6E839E), outlineVariant = Color(0xFFC5D5E8),
        )
        Rose -> if (dark) darkColorScheme(
            primary = Color(0xFFFF88AA), onPrimary = Color(0xFF260914),
            primaryContainer = Color(0xFF401D2E), onPrimaryContainer = Color(0xFFFFDDE7),
            secondary = Color(0xFFE5A9BE), secondaryContainer = Color(0xFF381E2B), onSecondaryContainer = Color(0xFFFCE0E9),
            tertiary = Color(0xFFFFB784), tertiaryContainer = Color(0xFF452A18), onTertiaryContainer = Color(0xFFFFE5D4),
            background = Color(0xFF160B11), onBackground = Color(0xFFFFF2F5),
            surface = Color(0xFF23131C), onSurface = Color(0xFFFFF2F5),
            surfaceVariant = Color(0xFF361F2C), onSurfaceVariant = Color(0xFFCBA6B3),
            surfaceContainer = Color(0xFF2B1822), outline = Color(0xFF7A5161), outlineVariant = Color(0xFF442636),
        ) else lightColorScheme(
            primary = Color(0xFFC43B62), onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFFCE0E8), onPrimaryContainer = Color(0xFF571026),
            secondary = Color(0xFF8C4C60), secondaryContainer = Color(0xFFF5E4E9), onSecondaryContainer = Color(0xFF401C28),
            tertiary = Color(0xFFA85B2A), tertiaryContainer = Color(0xFFFCE7D7), onTertiaryContainer = Color(0xFF4F240A),
            background = Color(0xFFFAF0F2), onBackground = Color(0xFF2A141B),
            surface = Color(0xFFFFFAFB), onSurface = Color(0xFF2A141B),
            surfaceVariant = Color(0xFFF2E2E6), onSurfaceVariant = Color(0xFF6B4852),
            surfaceContainer = Color(0xFFF6E9EC), outline = Color(0xFF9E7783), outlineVariant = Color(0xFFE6CFD6),
        )
        Lavender -> if (dark) darkColorScheme(
            primary = Color(0xFFB692FF), onPrimary = Color(0xFF160B2E),
            primaryContainer = Color(0xFF2D2052), onPrimaryContainer = Color(0xFFECE3FF),
            secondary = Color(0xFFC2B2EB), secondaryContainer = Color(0xFF292145), onSecondaryContainer = Color(0xFFE8E1FA),
            tertiary = Color(0xFFF296D4), tertiaryContainer = Color(0xFF451E3B), onTertiaryContainer = Color(0xFFFFDDF2),
            background = Color(0xFF0E0B1A), onBackground = Color(0xFFF5F2FF),
            surface = Color(0xFF19132B), onSurface = Color(0xFFF5F2FF),
            surfaceVariant = Color(0xFF292045), onSurfaceVariant = Color(0xFFB3A6D6),
            surfaceContainer = Color(0xFF201836), outline = Color(0xFF61528A), outlineVariant = Color(0xFF342A54),
        ) else lightColorScheme(
            primary = Color(0xFF6941C6), onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFE7DEFF), onPrimaryContainer = Color(0xFF2A1461),
            secondary = Color(0xFF5D4C87), secondaryContainer = Color(0xFFE9E3F8), onSecondaryContainer = Color(0xFF271D42),
            tertiary = Color(0xFF9E3B7B), tertiaryContainer = Color(0xFFFCE0F0), onTertiaryContainer = Color(0xFF4A1237),
            background = Color(0xFFF1EEF9), onBackground = Color(0xFF1D1530),
            surface = Color(0xFFFAF9FF), onSurface = Color(0xFF1D1530),
            surfaceVariant = Color(0xFFE4DEF5), onSurfaceVariant = Color(0xFF564B73),
            surfaceContainer = Color(0xFFECE7F7), outline = Color(0xFF8376A3), outlineVariant = Color(0xFFD3C9EB),
        )
        Amber -> if (dark) darkColorScheme(
            primary = Color(0xFFF5B85B), onPrimary = Color(0xFF241604),
            primaryContainer = Color(0xFF3E2D16), onPrimaryContainer = Color(0xFFFFEAD0),
            secondary = Color(0xFFDEC196), secondaryContainer = Color(0xFF362A19), onSecondaryContainer = Color(0xFFF7E8D2),
            tertiary = Color(0xFFEFA175), tertiaryContainer = Color(0xFF422719), onTertiaryContainer = Color(0xFFFFE3D4),
            background = Color(0xFF141009), onBackground = Color(0xFFFFF7EB),
            surface = Color(0xFF211A10), onSurface = Color(0xFFFFF7EB),
            surfaceVariant = Color(0xFF33291B), onSurfaceVariant = Color(0xFFCBB99E),
            surfaceContainer = Color(0xFF292114), outline = Color(0xFF786548), outlineVariant = Color(0xFF423421),
        ) else lightColorScheme(
            primary = Color(0xFFA85E0B), onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFFAEBCE), onPrimaryContainer = Color(0xFF452400),
            secondary = Color(0xFF7A5B36), secondaryContainer = Color(0xFFF3E8D4), onSecondaryContainer = Color(0xFF382610),
            tertiary = Color(0xFF9C4B26), tertiaryContainer = Color(0xFFFCE3D6), onTertiaryContainer = Color(0xFF471C08),
            background = Color(0xFFF8F2E8), onBackground = Color(0xFF261B0E),
            surface = Color(0xFFFFFCF6), onSurface = Color(0xFF261B0E),
            surfaceVariant = Color(0xFFEEE4D3), onSurfaceVariant = Color(0xFF66513A),
            surfaceContainer = Color(0xFFF3ECE0), outline = Color(0xFF947D63), outlineVariant = Color(0xFFE0D1B8),
        )
    }

    companion object {
        val Default: UiStyle = Aurora
        val LiquidStyles: List<UiStyle> = entries.filter(UiStyle::isLiquid)
        fun fromName(name: String?): UiStyle = entries.firstOrNull { it.name == name } ?: Default
        fun liquidFromName(name: String?): UiStyle = entries.firstOrNull { it.name == name && it.isLiquid } ?: Default
    }
}

internal val LocalUiStyle = compositionLocalOf { UiStyle.Default }

internal enum class LiquidMaterial { Frosted, Clear, Tinted, Lens }

private const val LIQUID_SURFACE_AGSL = """
uniform float2 uSize;
uniform float uRadius;
uniform float uRimWidth;
uniform float4 uTintTop;
uniform float4 uTintBottom;
uniform float4 uAccent;
uniform float uDark;
uniform float uRefraction;
float sdRoundRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}
half4 main(float2 fragCoord) {
    float2 halfSize = max(uSize * 0.5, float2(1.0));
    float r = min(uRadius, min(halfSize.x, halfSize.y));
    float2 p = fragCoord - halfSize;
    float d = sdRoundRect(p, halfSize, r);
    float aa = clamp(1.0 - smoothstep(-0.75, 0.75, d), 0.0, 1.0);
    if (aa <= 0.001) return half4(0.0);
    float2 uv = fragCoord / max(uSize, float2(1.0));
    float edgePx = max(-d, 0.0);
    float rimBand = max(uRimWidth, 3.0);
    float rim = exp(-edgePx / (rimBand * 0.42));
    float2 eps = float2(1.0, 0.0);
    float2 grad = float2(
        sdRoundRect(p + eps.xy, halfSize, r) - sdRoundRect(p - eps.xy, halfSize, r),
        sdRoundRect(p + eps.yx, halfSize, r) - sdRoundRect(p - eps.yx, halfSize, r)
    );
    float2 n2 = grad / max(length(grad), 0.0001);
    float topLight = clamp(-n2.y * 0.75 - n2.x * 0.32 + 0.35, 0.0, 1.0);
    float bottomBounce = clamp(n2.y * 0.72 + n2.x * 0.25 + 0.12, 0.0, 1.0);
    float4 base = mix(uTintTop, uTintBottom, smoothstep(0.0, 1.0, uv.y));
    float3 specColor = float3(1.0) * (rim * topLight * mix(0.30, 0.18, uDark) * uRefraction);
    float3 dispersion = float3(
        max(0.0, -n2.x) * 0.10,
        0.02,
        max(0.0, n2.x) * 0.12 + max(0.0, -n2.y) * 0.06
    ) * rim * uRefraction;
    float3 bounceColor = mix(float3(0.95, 0.98, 1.0), uAccent.rgb, 0.45) * (rim * bottomBounce * mix(0.14, 0.16, uDark));
    float hairline = 1.0 - smoothstep(0.0, 2.2, edgePx);
    float3 edgeColor = mix(float3(1.0, 1.0, 1.0), mix(float3(0.86, 0.93, 1.0), uAccent.rgb, 0.22), uDark);
    float edgeStrength = hairline * (mix(0.46, 0.22, uDark) + mix(0.50, 0.34, uDark) * topLight);
    float3 rgb = clamp(base.rgb + specColor + dispersion + bounceColor + edgeColor * edgeStrength, 0.0, 1.0);
    float alpha = clamp(base.a + hairline * mix(0.28, 0.24, uDark) + rim * 0.06, 0.0, 0.96) * aa;
    return half4(rgb * alpha, alpha);
}
"""

@Volatile
private var agslUnavailable = false

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun createSurfaceBrush(
    width: Float,
    height: Float,
    radiusPx: Float,
    rimPx: Float,
    top: Color,
    bottom: Color,
    accent: Color,
    dark: Boolean,
    refraction: Float,
): ShaderBrush? {
    if (agslUnavailable || width <= 1f || height <= 1f) return null
    return try {
        val shader = RuntimeShader(LIQUID_SURFACE_AGSL)
        shader.setFloatUniform("uSize", width, height)
        shader.setFloatUniform("uRadius", radiusPx.coerceAtLeast(0f))
        shader.setFloatUniform("uRimWidth", rimPx.coerceAtLeast(3f))
        shader.setFloatUniform("uTintTop", top.red, top.green, top.blue, top.alpha)
        shader.setFloatUniform("uTintBottom", bottom.red, bottom.green, bottom.blue, bottom.alpha)
        shader.setFloatUniform("uAccent", accent.red, accent.green, accent.blue, accent.alpha)
        shader.setFloatUniform("uDark", if (dark) 1f else 0f)
        shader.setFloatUniform("uRefraction", refraction)
        ShaderBrush(shader)
    } catch (_: Throwable) {
        agslUnavailable = true
        null
    }
}

@Composable
internal fun Modifier.liquidGlass(
    material: LiquidMaterial,
    cornerRadius: Dp,
    scheme: ColorScheme,
    dark: Boolean,
    customTint: Color? = null,
): Modifier {
    val opacity = LocalOptions.current.number("ui.opacity", 100).coerceIn(40, 140) / 100f
    return drawWithCache {
    val radiusPx = cornerRadius.toPx().coerceAtMost(minOf(size.width, size.height) * 0.5f)
    val rimDp = if (material == LiquidMaterial.Lens) 4.5.dp else 5.5.dp
    val rimPx = rimDp.toPx()
    val accent = scheme.primary
    val (tintTop, tintBottom, refraction) = when (material) {
        LiquidMaterial.Tinted -> {
            val base = customTint ?: scheme.primaryContainer
            if (dark) Triple(lerp(base, Color.White, 0.08f).copy(alpha = 0.78f), base.copy(alpha = 0.68f), 1.05f)
            else Triple(lerp(base, Color.White, 0.32f).copy(alpha = 0.80f), base.copy(alpha = 0.66f), 1.05f)
        }
        LiquidMaterial.Lens -> {
            if (dark) Triple(lerp(accent, Color.White, 0.25f).copy(alpha = 0.34f), accent.copy(alpha = 0.20f), 1.18f)
            else Triple(lerp(scheme.primaryContainer, Color.White, 0.55f).copy(alpha = 0.74f), scheme.primaryContainer.copy(alpha = 0.56f), 1.18f)
        }
        LiquidMaterial.Clear -> {
            if (dark) Triple(lerp(scheme.surface, Color.White, 0.06f).copy(alpha = 0.74f), scheme.surface.copy(alpha = 0.64f), 1.08f)
            else Triple(Color.White.copy(alpha = 0.78f), lerp(scheme.surfaceVariant, Color.White, 0.60f).copy(alpha = 0.66f), 1.08f)
        }
        LiquidMaterial.Frosted -> {
            val base = customTint ?: scheme.surface
            if (dark) Triple(lerp(base, Color.White, 0.05f).copy(alpha = 0.64f), base.copy(alpha = 0.54f), 0.92f)
            else Triple(Color.White.copy(alpha = 0.70f), lerp(base, Color.White, 0.50f).copy(alpha = 0.58f), 0.92f)
        }
    }

    val top = tintTop.copy(alpha = (tintTop.alpha * opacity).coerceIn(0f, 1f))
    val bottom = tintBottom.copy(alpha = (tintBottom.alpha * opacity).coerceIn(0f, 1f))
    val agslBrush = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        createSurfaceBrush(size.width, size.height, radiusPx, rimPx, top, bottom, accent, dark, refraction)
    } else null

    val fillBrush = Brush.verticalGradient(listOf(top, bottom))
    val borderBrush = Brush.verticalGradient(
        listOf(
            if (dark) lerp(accent, Color.White, 0.55f).copy(alpha = 0.44f) else Color.White.copy(alpha = 0.92f),
            if (dark) accent.copy(alpha = 0.18f) else accent.copy(alpha = 0.22f),
        )
    )
    val strokePx = 1.dp.toPx()

    onDrawBehind {
        if (agslBrush != null) {
            drawRect(brush = agslBrush)
        } else {
            val cr = CornerRadius(radiusPx, radiusPx)
            drawRoundRect(brush = fillBrush, cornerRadius = cr)
            val half = strokePx * 0.5f
            drawRoundRect(
                brush = borderBrush,
                topLeft = Offset(half, half),
                size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
                cornerRadius = CornerRadius((radiusPx - half).coerceAtLeast(0f)),
                style = Stroke(width = strokePx),
            )
        }
    }
    }
}

/** 全屏无接缝极光画布（仅液态玻璃模式下绘制；静止零空转开销）。 */
@Composable
internal fun LiquidAuroraBackdrop(style: UiStyle, modifier: Modifier = Modifier) {
    if (!style.isLiquid) return
    val dark = LocalDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    val orb1 = if (dark) style.darkOrb1 else style.lightOrb1
    val orb2 = if (dark) style.darkOrb2 else style.lightOrb2
    val orb3 = if (dark) style.darkOrb3 else style.lightOrb3
    val frost = LocalOptions.current.number("ui.frost", 12).coerceIn(0, 32)
    Canvas(modifier.fillMaxSize().blur(frost.dp)) {
        drawRect(scheme.background)
        fun orb(color: Color, x: Float, y: Float, radius: Float) {
            if (color.alpha <= 0f || radius <= 1f) return
            drawCircle(
                brush = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center = Offset(x, y), radius = radius),
                radius = radius,
                center = Offset(x, y),
            )
        }
        val w = size.width
        val h = size.height
        orb(orb1, w * 0.14f, h * 0.10f, w * 0.88f)
        orb(orb2, w * 0.90f, h * 0.76f, w * 0.82f)
        orb(orb3, w * 0.84f, h * 0.22f, w * 0.64f)
        orb(orb3, w * 0.10f, h * 0.88f, w * 0.58f)
    }
}

/** 统一玻璃卡片容器：经典模式透传原生 Material 3 Surface，液态模式启用无方框水晶表面。 */
@Composable
internal fun GlassSurface(
    modifier: Modifier = Modifier,
    material: LiquidMaterial = LiquidMaterial.Frosted,
    cornerRadius: Dp = 18.dp,
    classicCornerRadius: Dp = if (cornerRadius >= 22.dp) 22.dp else 15.dp,
    classicColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    liquidTint: Color? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val style = LocalUiStyle.current
    if (!style.isLiquid) {
        val classicShape = RoundedCornerShape(classicCornerRadius)
        if (onClick != null) {
            Surface(
                onClick = onClick,
                enabled = enabled,
                modifier = modifier,
                shape = classicShape,
                color = classicColor,
                contentColor = contentColor,
                content = content,
            )
        } else {
            Surface(
                modifier = modifier,
                shape = classicShape,
                color = classicColor,
                contentColor = contentColor,
                content = content,
            )
        }
        return
    }
    val shape = RoundedCornerShape(cornerRadius)

    val dark = LocalDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && onClick != null && enabled) 0.978f else 1f,
        animationSpec = if (LocalOptions.current.reduced) snap() else spring(dampingRatio = 0.48f, stiffness = 460f),
        label = "glassPressScale",
    )

    val clickModifier = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
    } else Modifier

    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(
            modifier = modifier
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .clip(shape)
                .liquidGlass(material, cornerRadius, scheme, dark, liquidTint)
                .then(clickModifier),
        ) {
            content()
        }
    }
}

/** 悬浮液态玻璃胶囊底栏：全圆角透镜按阻尼弹簧飞跃，零切页方框波纹。 */
@Composable
internal fun LiquidBottomBar(
    selectedTab: MainTab,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    val tabs = LocalOptions.current.tabs
    val targetIndex = tabs.indexOf(selectedTab).coerceAtLeast(0).toFloat()
    val animatedIndex by animateFloatAsState(
        targetValue = targetIndex,
        animationSpec = if (LocalOptions.current.reduced) snap() else spring(dampingRatio = 0.62f, stiffness = 320f),
        label = "liquidNavLens",
    )
    val travel = abs(targetIndex - animatedIndex).coerceAtMost(1f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(RoundedCornerShape(32.dp))
                .liquidGlass(LiquidMaterial.Clear, 32.dp, scheme, dark)
                .padding(horizontal = 6.dp, vertical = 5.dp),
        ) {
            val slotWidth = maxWidth / tabs.size
            val lensStretch = 1f + 0.14f * travel
            val lensWidth = (slotWidth * 0.92f * lensStretch).coerceAtMost(maxWidth)
            val center = slotWidth * (animatedIndex + 0.5f)
            val lensLeft = (center - lensWidth * 0.5f).coerceIn(0.dp, (maxWidth - lensWidth).coerceAtLeast(0.dp))

            // 滑动液态折射透镜
            Box(
                modifier = Modifier
                    .padding(start = lensLeft, top = (1.5f * travel).dp, bottom = (1.5f * travel).dp)
                    .width(lensWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(26.dp))
                    .liquidGlass(LiquidMaterial.Lens, 26.dp, scheme, dark),
            )

            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                tabs.forEachIndexed { index, entry ->
                    val isSelected = entry == selectedTab
                    val focusBoost = (1f - abs(index - animatedIndex)).coerceIn(0f, 1f)
                    val iconScale = 1f + 0.07f * focusBoost * focusBoost
                    val tint = lerp(scheme.onSurfaceVariant, scheme.primary, focusBoost)
                    val interaction = remember { MutableInteractionSource() }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics {
                                selected = isSelected
                                contentDescription = entry.title
                            }
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(entry) },
                            )
                            .graphicsLayer {
                                scaleX = iconScale
                                scaleY = iconScale
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Glyph(
                            symbol = entry.icon,
                            modifier = Modifier.size(22.dp),
                            color = tint,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = tint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 个人中心「外观与界面」紧凑控制区：
 * 单行完成「经典 / 液态」切换，液态模式下 5 套配色同屏全部展示，无需横滑。
 */
@Composable
internal fun UiModeAppearanceCard(
    current: UiStyle,
    themeMode: ThemeMode,
    onToggleLiquid: (Boolean) -> Unit,
    onSelectStyle: (UiStyle) -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit,
) {
    val dark = LocalDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    val isLiquid = current.isLiquid

    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("界面排版与风格", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (isLiquid) current.title else "原版松绿",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // 紧凑型 原版经典 / 液态玻璃 切换胶囊
                Surface(
                    color = if (isLiquid) {
                        if (dark) Color.White.copy(alpha = 0.08f) else scheme.surfaceVariant.copy(alpha = 0.62f)
                    } else {
                        scheme.surfaceVariant
                    },
                    shape = RoundedCornerShape(11.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        ModeSegmentButton(
                            title = "经典",
                            selected = !isLiquid,
                            isLiquidHost = isLiquid,
                            onClick = { if (isLiquid) onToggleLiquid(false) },
                        )
                        ModeSegmentButton(
                            title = "液态",
                            selected = isLiquid,
                            isLiquidHost = isLiquid,
                            onClick = { if (!isLiquid) onToggleLiquid(true) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("明暗模式", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                Surface(
                    color = if (isLiquid) {
                        if (dark) Color.White.copy(alpha = 0.08f) else scheme.surfaceVariant.copy(alpha = 0.62f)
                    } else {
                        scheme.surfaceVariant
                    },
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (mode in ThemeMode.entries) {
                            ModeSegmentButton(
                                title = mode.title,
                                selected = themeMode == mode,
                                isLiquidHost = isLiquid,
                                onClick = { onSelectThemeMode(mode) },
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = isLiquid) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    UiStyle.LiquidStyles.forEach { preset ->
                        LiquidPaletteChip(
                            style = preset,
                            selected = preset == current,
                            dark = dark,
                            onClick = { onSelectStyle(preset) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeSegmentButton(
    title: String,
    selected: Boolean,
    isLiquidHost: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val shape = RoundedCornerShape(8.dp)
    val interaction = remember { MutableInteractionSource() }
    val bgModifier = when {
        selected && isLiquidHost -> Modifier
            .clip(shape)
            .liquidGlass(LiquidMaterial.Lens, 8.dp, scheme, dark)
        else -> Modifier.clip(shape)
    }
    val containerColor = when {
        selected && !isLiquidHost -> scheme.surface
        else -> Color.Transparent
    }
    Surface(
        color = containerColor,
        contentColor = if (selected) scheme.primary else scheme.onSurfaceVariant,
        shape = shape,
        shadowElevation = if (selected && !isLiquidHost) 1.dp else 0.dp,
        modifier = modifier
            .then(bgModifier)
            .semantics { this.selected = selected }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LiquidPaletteChip(
    style: UiStyle,
    selected: Boolean,
    dark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val previewScheme = remember(style, dark) { style.colorScheme(dark) }
    val hostScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = if (LocalOptions.current.reduced) snap() else spring(dampingRatio = 0.5f, stiffness = 450f),
        label = "paletteChipPress",
    )

    Surface(
        color = if (selected) {
            if (dark) hostScheme.primaryContainer.copy(alpha = 0.54f) else hostScheme.primaryContainer.copy(alpha = 0.76f)
        } else {
            if (dark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.48f)
        },
        border = BorderStroke(
            width = if (selected) 1.3.dp else 0.7.dp,
            color = if (selected) hostScheme.primary else hostScheme.outlineVariant.copy(alpha = 0.55f),
        ),
        shape = shape,
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .semantics {
                this.selected = selected
                contentDescription = style.title
            }
            .clickable(interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onClick),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Canvas(Modifier.size(18.dp).clip(CircleShape)) {
                drawRect(previewScheme.background)
                val o1 = if (dark) style.darkOrb1 else style.lightOrb1
                val o2 = if (dark) style.darkOrb2 else style.lightOrb2
                drawCircle(
                    brush = Brush.radialGradient(listOf(o1.copy(alpha = 0.95f), previewScheme.primary)),
                    radius = size.minDimension * 0.65f,
                    center = Offset(size.width * 0.32f, size.height * 0.32f),
                )
                drawCircle(
                    brush = Brush.radialGradient(listOf(o2.copy(alpha = 0.85f), Color.Transparent)),
                    radius = size.minDimension * 0.55f,
                    center = Offset(size.width * 0.78f, size.height * 0.76f),
                )
            }
            Text(
                text = style.shortTitle,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) hostScheme.primary else hostScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
