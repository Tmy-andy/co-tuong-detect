package cotuong.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Light wood palette shared by every screen and the board painter
object Wood {
    val Paper = Color(0xFFF7EEDC); val Paper2 = Color(0xFFFCF6EA); val Paper3 = Color(0xFFF1E3C6)
    val Wood1 = Color(0xFFEFD09A); val Wood2 = Color(0xFFDDB176); val Edge = Color(0xFFA8773F)
    val Ink = Color(0xFF3B2716); val Ink2 = Color(0xFF6B4F35); val Line = Color(0xFF5B3A1A)
    val Red = Color(0xFFB3261E); val Red2 = Color(0xFF8F1D17); val RedTop = Color(0xFFC9372C); val RedBottom = Color(0xFFA3221B)
    val Gold = Color(0xFFC9A227); val GoldSoft = Color(0xFFF6E3A1)
    val Green = Color(0xFF2E7D32); val GreenSoft = Color(0xFFEAF3E4); val GreenLine = Color(0xFFB9D5AD); val GreenInk = Color(0xFF2F4F24)
    val Amber = Color(0xFFFFF3D6); val AmberLine = Color(0xFFE6C77A)
    val Border = Color(0xFFE0C79C); val Border2 = Color(0xFFD2B685); val Divider = Color(0xFFE6D3B0)
    val Move = Color(0xFF1F6FB8)
}

val BodyFont = FontFamily(
    Font(R.font.be_vietnam_pro_regular, FontWeight.Normal), Font(R.font.be_vietnam_pro_medium, FontWeight.Medium),
    Font(R.font.be_vietnam_pro_semibold, FontWeight.SemiBold), Font(R.font.be_vietnam_pro_bold, FontWeight.Bold),
)
val NumberFont = FontFamily(Font(R.font.lora_bold, FontWeight.Bold))

// Wood grain texture for backgrounds, provided once by the theme
val LocalGrain = staticCompositionLocalOf<ImageBitmap?> { null }

// Titles and body text both use Be Vietnam Pro; titles are bold
@Composable
fun CoTuongTheme(content: @Composable () -> Unit) {
    val b = TextStyle(fontFamily = BodyFont, color = Wood.Ink)
    val typography = Typography(
        headlineSmall = TextStyle(fontFamily = BodyFont, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 32.sp, color = Wood.Ink),
        titleLarge = TextStyle(fontFamily = BodyFont, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 29.sp, color = Wood.Ink),
        titleMedium = TextStyle(fontFamily = BodyFont, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 27.sp, color = Wood.Ink),
        titleSmall = TextStyle(fontFamily = BodyFont, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 25.sp, color = Wood.Ink),
        bodyLarge = b.copy(fontSize = 17.sp, lineHeight = 25.sp), bodyMedium = b.copy(fontSize = 16.sp, lineHeight = 23.sp),
        bodySmall = b.copy(fontSize = 14.sp, lineHeight = 20.sp, color = Wood.Ink2),
        labelLarge = b.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold), labelMedium = b.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
        labelSmall = b.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
    )
    val colors = lightColorScheme(
        primary = Wood.Red, onPrimary = Wood.Paper2, secondary = Wood.Edge, background = Wood.Paper, onBackground = Wood.Ink,
        surface = Wood.Paper2, onSurface = Wood.Ink, surfaceVariant = Wood.Paper3, onSurfaceVariant = Wood.Ink2, outline = Wood.Border2,
        surfaceContainerLow = Wood.Paper2, surfaceContainer = Wood.Paper2, surfaceContainerHigh = Wood.Paper2,
    )
    val grain = ImageBitmap.imageResource(R.drawable.wood_grain)
    CompositionLocalProvider(LocalGrain provides grain) { MaterialTheme(colorScheme = colors, typography = typography, content = content) }
}

// Vertical wood gradient with repeating grain; strong = planks and buttons, soft = paper pages
fun Modifier.wood(top: Color = Color(0xFFEFD09A), bottom: Color = Color(0xFFDDB176), grainAlpha: Float = 1f): Modifier = composed {
    val g = LocalGrain.current
    val brush = remember(g) { g?.let { ShaderBrush(ImageShader(it, TileMode.Repeated, TileMode.Repeated)) } }
    drawBehind {
        drawRect(Brush.verticalGradient(listOf(top, bottom)))
        if (brush != null) drawRect(brush, alpha = grainAlpha)
    }
}

fun Modifier.paper(): Modifier = wood(Wood.Paper, Wood.Paper, 0.18f)

// Stroke icons drawn from 24x24 path data (prefix "F" = filled shape), so no icon library is needed
object Ic {
    private fun circ(cx: Float, cy: Float, r: Float) = "M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0z"
    private fun rect(x: Float, y: Float, w: Float, h: Float) = "M$x,${y}h${w}v${h}h${-w}z"
    private fun make(vararg d: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        for (p in d) {
            val filled = p.startsWith("F")
            addPath(PathParser().parsePathString(p.removePrefix("F")).toNodes(),
                fill = if (filled) SolidColor(Color.Black) else null, stroke = if (filled) null else SolidColor(Color.Black),
                strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }
    }.build()
    val Back = make("M15 5l-7 7 7 7")
    val Link = make("M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1", "M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1")
    val Paste = make(rect(6f, 4f, 12f, 17f), "M9 3h6v3H9z")
    val Download = make("M12 4v11M7 10l5 5 5-5M5 20h14")
    val Folder = make("M3 7a1 1 0 0 1 1-1h5l2 2h9a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1z")
    val Info = make(circ(12f, 12f, 9f), "M12 11v5M12 8h.01")
    val More = make("F" + circ(12f, 5.5f, 1.7f), "F" + circ(12f, 12f, 1.7f), "F" + circ(12f, 18.5f, 1.7f))
    val Moves = make("M5 6h14M5 12h10M5 18h12")
    val Trash = make("M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v6M14 11v6")
    val Check = make("M5 12.5l4.5 4.5L19 7.5")
    val Target = make(circ(12f, 12f, 7f), circ(12f, 12f, 2f), "M12 2v3M12 19v3M2 12h3M19 12h3")
    val Grid = make(rect(4f, 4f, 16f, 16f), "M4 9.3h16M4 14.6h16M9.3 4v16M14.6 4v16")
    val Up = make("M12 19V5M6 11l6-6 6 6"); val Down = make("M12 5v14M6 13l6 6 6-6")
    val Left = make("M19 12H5M11 6l-6 6 6 6"); val Right = make("M5 12h14M13 6l6 6-6 6")
    val Play = make("FM9 6.2v11.6a.8.8 0 0 0 1.2.7l9.2-5.8a.8.8 0 0 0 0-1.4L10.2 5.5A.8.8 0 0 0 9 6.2z")
    val Pause = make("F" + rect(6.5f, 5f, 4f, 14f), "F" + rect(13.5f, 5f, 4f, 14f))
    val Prev = make("M14.5 6l-6 6 6 6"); val Next = make("M9.5 6l6 6-6 6")
    val First = make("M7 6v12M17 6l-6 6 6 6"); val Last = make("M17 6v12M7 6l6 6-6 6")
    val Edit = make("M4 20h4L19 9l-4-4L4 16z", "M13 7l4 4")
    val Share = make(circ(18f, 5.5f, 2.5f), circ(6f, 12f, 2.5f), circ(18f, 18.5f, 2.5f), "M8.2 10.8l7.6-4.2M8.2 13.2l7.6 4.2")
    val Film = make(rect(3f, 5f, 18f, 14f), "FM10 9.2l5 2.8-5 2.8z")
    val Stop = make("F" + rect(6f, 6f, 12f, 12f))
}

@Composable
fun AppIcon(v: ImageVector, size: Dp = 22.dp, tint: Color = LocalContentColor.current) = Icon(v, null, Modifier.size(size), tint = tint)

enum class Btn { Primary, Wood, Ghost, Danger }

// Large button (56dp by default) in one of four styles
@Composable
fun BigButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, style: Btn = Btn.Primary,
    icon: ImageVector? = null, enabled: Boolean = true, height: Dp = 56.dp,
) {
    val shape = RoundedCornerShape(14.dp)
    val fg = when (style) { Btn.Primary -> Wood.Paper2; Btn.Danger -> Wood.Red; else -> Wood.Ink }
    val base = modifier.height(height).alpha(if (enabled) 1f else 0.5f)
    val styled = when (style) {
        Btn.Primary -> base.shadow(3.dp, shape).clip(shape).background(Brush.verticalGradient(listOf(Wood.RedTop, Wood.RedBottom)))
        Btn.Wood -> base.shadow(2.dp, shape).clip(shape).wood(Color(0xFFF0D29E), Color(0xFFDDB176), 0.5f).border(1.dp, Wood.Edge, shape)
        Btn.Ghost -> base.clip(shape).border(1.5.dp, Wood.Border2, shape)
        Btn.Danger -> base.clip(shape).border(1.5.dp, Color(0xFFD98E86), shape)
    }
    Row(styled.clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            if (icon != null) { AppIcon(icon, 22.dp); Spacer(Modifier.width(10.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
        }
    }
}

// Paper card with a warm border and soft shadow
@Composable
fun PaperCard(modifier: Modifier = Modifier, fill: Color = Wood.Paper2, line: Color = Wood.Border, padding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.fillMaxWidth().shadow(2.dp, shape, ambientColor = Color(0x335B3A1A), spotColor = Color(0x335B3A1A)).clip(shape).background(fill).border(1.dp, line, shape).padding(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

// App logo (same artwork as the launcher icon)
@Composable
fun Logo(size: Dp = 48.dp) {
    androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.app_logo), "Cờ Tướng",
        Modifier.size(size).shadow(2.dp, RoundedCornerShape(size / 4)).clip(RoundedCornerShape(size / 4)))
}

// Wooden header bar under the status bar: optional back button, title, subtitle
@Composable
fun Plank(title: String, sub: String? = null, onBack: (() -> Unit)? = null, lead: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().wood(Color(0xFFEACB94), Color(0xFFD9AA6C), 0.55f).windowInsetsPadding(WindowInsets.statusBars)
        .drawBehind { drawLine(Wood.Edge, androidx.compose.ui.geometry.Offset(0f, size.height), androidx.compose.ui.geometry.Offset(size.width, size.height), 2.dp.toPx()) }
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (onBack != null) Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x8CFFF8EA)).border(1.dp, Color(0x4D784F28), RoundedCornerShape(12.dp))
            .clickable(onClick = onBack), contentAlignment = Alignment.Center) { AppIcon(Ic.Back, tint = Wood.Ink) }
        lead?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = if (lead != null) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge, maxLines = 1)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}

// Connected choice buttons (speed picker)
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.clip(shape).background(Wood.Paper2).border(1.dp, Color(0xFFD8BE92), shape).height(40.dp)) {
        options.forEachIndexed { i, t ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Wood.Divider))
            Box(Modifier.fillMaxHeight().widthIn(min = 46.dp).background(if (i == selected) Wood.Red else Color.Transparent).clickable { onSelect(i) }.padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center) {
                Text(t, style = MaterialTheme.typography.labelMedium, color = if (i == selected) Wood.Paper2 else Wood.Ink)
            }
        }
    }
}

// Page body: scrolls, keeps a phone-like width centred on tablets and in landscape
@Composable
fun PageColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).imePadding().padding(16.dp)
            .windowInsetsPadding(WindowInsets.navigationBars), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

// Round, borderless icon button with a 44dp touch target
@Composable
fun RoundIcon(v: ImageVector, onClick: () -> Unit, size: Dp = 44.dp, iconSize: Dp = 22.dp, tint: Color = Wood.Ink, bg: Color = Color.Transparent) {
    Box(Modifier.size(size).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) { AppIcon(v, iconSize, tint) }
}

@Composable
fun Tip(text: String, icon: ImageVector = Ic.Info) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppIcon(icon, 18.dp, Wood.Ink2)
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

val PaperBorder = BorderStroke(1.dp, Wood.Border)
