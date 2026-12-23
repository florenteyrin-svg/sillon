@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package app.sillon.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sillon.R
import app.sillon.data.Settings
import java.util.Locale
import kotlinx.coroutines.launch

/** The band behind the big title of the main screens. */
class HeaderSpec(
    val content: Color,
    val sub: Color,
    /** Flat colour of the back bar on the sub-screens (Transparent: none). */
    val bar: Color,
    val padBottom: Dp = 8.dp,
    val draw: DrawScope.() -> Unit,
    /** Small strip under the title (vu-meter, faders, strobe dots). */
    val deco: (@Composable () -> Unit)? = null,
)

/**
 * A look for the whole app (colours, fonts, title band, covers, mini player, tab bar). The screens and the
 * menus stay the same; the full-screen player and the landscape view keep their own look.
 */
class SillonStyle(
    val id: String,
    val name: String,
    val blurb: String,
    val colors: ColorScheme? = null,
    val title: TextStyle = TextStyle(),
    val titleUpper: Boolean = false,
    val titleDot: Color? = null,
    val titleStamp: Boolean = false,
    val section: TextStyle = TextStyle(),
    val sectionUpper: Boolean = false,
    val sectionChip: Color? = null,
    val sectionChipText: Color = Color.Unspecified,
    val row: TextStyle = TextStyle(),
    val rowUpper: Boolean = false,
    val rowCard: Color? = null,
    val divider: Color? = null,
    val dividerWidth: Dp = Dp.Hairline,
    val header: HeaderSpec? = null,
    val cover: Shape = RoundedCornerShape(10.dp),
    val coverShadow: Dp = 0.dp,
    val coverShadowColor: Color = Color.Black,
    val coverHard: Color? = null,
    val coverRing: Color? = null,
    val coverRingWidth: Dp = 1.dp,
    val priceTag: Boolean = false,
    val card: Color? = null,
    val cardBorder: Color? = null,
    val cardBorderWidth: Dp = 1.dp,
    val cardShape: Shape = RoundedCornerShape(18.dp),
    val cardContent: Color? = null,
    val cardSub: Color? = null,
    val mini: Color? = null,
    val miniContent: Color? = null,
    val miniSub: Color? = null,
    val miniBorder: Color? = null,
    val miniShape: Shape = RoundedCornerShape(16.dp),
    val miniCover: Dp = 8.dp,
    val nav: Color? = null,
    val navContent: Color? = null,
    val navSelected: Color? = null,
    val navTop: Color? = null,
    val navTopWidth: Dp = 1.dp,
    val navLabel: TextStyle = TextStyle(),
    val navUpper: Boolean = false,
) {
    val isClassic get() = colors == null
}

val LocalStyle = compositionLocalOf { Themes.Classic }

/** The chosen look; kept in the settings, changed from Réglages. */
object Themes {
    val id = mutableStateOf("classic")
    fun load(settings: Settings) { id.value = settings.appTheme }
    /** Picked by the user: shown at once, then sent to the PC and the Apple TV through the server. */
    fun set(ctx: AppContext, v: String) {
        val settings = ctx.app.settings
        settings.appTheme = v; id.value = v
        settings.put("themeToSend", "1")
        ctx.scope.launch { sync(ctx) }
    }

    /** The same theme on every device: sends the one picked here, or takes the one picked elsewhere. */
    suspend fun sync(ctx: AppContext) {
        val settings = ctx.app.settings
        runCatching {
            if (settings.get("themeToSend", "") == "1") {
                val v = settings.appTheme
                ctx.api.setLook(v)
                if (settings.appTheme == v) settings.put("themeToSend", "")
                return@runCatching
            }
            val v = ctx.api.look()
            if (settings.get("themeToSend", "") == "1") return@runCatching // picked here meanwhile
            if (v.isEmpty()) { if (settings.appTheme != "classic") ctx.api.setLook(settings.appTheme) }
            else if (v != settings.appTheme && all.any { it.id == v }) { settings.appTheme = v; id.value = v }
        }.onFailure { android.util.Log.w("Sillon", "theme sync: ${it.message}") }
    }
    fun byId(v: String) = all.firstOrNull { it.id == v } ?: Classic

    private fun scheme(dark: Boolean, bg: Long, text: Long, dim: Long, card: Long, line: Long, accent: Long, onAccent: Color = Color.White): ColorScheme {
        val b = Color(bg); val t = Color(text); val d = Color(dim); val c = Color(card); val l = Color(line); val a = Color(accent)
        return if (dark) darkColorScheme(
            primary = a, onPrimary = onAccent, primaryContainer = c, onPrimaryContainer = t, secondary = a, onSecondary = onAccent,
            secondaryContainer = c, onSecondaryContainer = t, background = b, onBackground = t, surface = b, onSurface = t,
            surfaceVariant = c, onSurfaceVariant = d, outline = l, outlineVariant = l, surfaceContainerLowest = b, surfaceContainerLow = b,
            surfaceContainer = c, surfaceContainerHigh = c, surfaceContainerHighest = c, inverseSurface = t, inverseOnSurface = b,
        ) else lightColorScheme(
            primary = a, onPrimary = onAccent, primaryContainer = c, onPrimaryContainer = t, secondary = a, onSecondary = onAccent,
            secondaryContainer = c, onSecondaryContainer = t, background = b, onBackground = t, surface = b, onSurface = t,
            surfaceVariant = c, onSurfaceVariant = d, outline = l, outlineVariant = l, surfaceContainerLowest = b, surfaceContainerLow = b,
            surfaceContainer = c, surfaceContainerHigh = c, surfaceContainerHighest = c, inverseSurface = t, inverseOnSurface = b,
        )
    }

    private fun v(res: Int, w: Int) = Font(res, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    private val DmSerif = FontFamily(Font(R.font.sillon_dmserif))
    private val Oswald = FontFamily(v(R.font.sillon_oswald, 400), v(R.font.sillon_oswald, 600))
    private val Righteous = FontFamily(Font(R.font.sillon_righteous))
    private val Pacifico = FontFamily(Font(R.font.sillon_pacifico))
    private val PlexMono = FontFamily(Font(R.font.sillon_plexmono))
    private val Playfair = FontFamily(
        Font(R.font.sillon_playfair_italic, FontWeight.Normal, FontStyle.Italic, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
        Font(R.font.sillon_playfair_italic, FontWeight.Medium, FontStyle.Italic, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    )
    private val SpecialElite = FontFamily(Font(R.font.sillon_specialelite))
    private val Monoton = FontFamily(Font(R.font.sillon_monoton))
    private val ArchivoBlack = FontFamily(Font(R.font.sillon_archivoblack))
    private val SpaceGrotesk = FontFamily(v(R.font.sillon_spacegrotesk, 500), v(R.font.sillon_spacegrotesk, 700))
    private val Nunito = FontFamily(v(R.font.sillon_nunito, 800))
    private val Bebas = FontFamily(Font(R.font.sillon_bebas))

    private fun glow(c: Color, r: Float = 28f) = Shadow(c, Offset.Zero, r)
    private fun DrawScope.bottomLine(c: Color, h: Dp, from: Float = 0f) =
        drawRect(c, Offset(0f, size.height - h.toPx() - from), Size(size.width, h.toPx()))

    val Classic = SillonStyle("classic", "Sillon (classique)", "Le look d'origine, clair ou sombre selon le téléphone")

    val all: List<SillonStyle> by lazy {
        listOf(
            Classic,
            SillonStyle(
                "salon", "Salon", "Bois sombre, crème, ambre, titres à empattement",
                colors = scheme(true, 0xFF1E1611, 0xFFF3EAD8, 0xFFCDB998, 0xFF2C2018, 0xFF3A2A1E, 0xFFE0A04A, Color(0xFF1E1611)),
                title = TextStyle(fontFamily = DmSerif, fontWeight = FontWeight.Normal, fontSize = 38.sp, letterSpacing = 0.sp, color = Color(0xFFF6E7C8)),
                section = TextStyle(fontFamily = DmSerif, fontWeight = FontWeight.Normal, fontSize = 22.sp, color = Color(0xFFF6E7C8)),
                header = HeaderSpec(Color(0xFFF6E7C8), Color(0xFFCDB998), Color(0xFF3B2A1F), draw = {
                    drawRect(Brush.verticalGradient(listOf(Color(0xFF3B2A1F), Color(0xFF2A1D15))))
                    val step = 46.dp.toPx(); var x = 0f
                    while (x < size.width) { drawRect(Color.Black.copy(alpha = 0.16f), Offset(x, 0f), Size(2.dp.toPx(), size.height)); x += step }
                    val c = Offset(size.width * 0.85f, size.height * 0.3f)
                    drawCircle(Brush.radialGradient(listOf(Color(0x44E0A04A), Color.Transparent), c, size.width * 0.45f), size.width * 0.45f, c)
                }),
                cover = RoundedCornerShape(3.dp), coverShadow = 8.dp,
                card = Color(0xFF2C2018), cardBorder = Color(0xFF4A3526), cardShape = RoundedCornerShape(14.dp),
                mini = Color(0xFF2C2018), miniBorder = Color(0xFF4A3526), miniShape = RoundedCornerShape(14.dp),
                nav = Color(0xFF17110D), navContent = Color(0xFFA8957A), navSelected = Color(0xFFE0A04A), navTop = Color(0xFF3A2A1E),
            ),
            SillonStyle(
                "hifi", "Hi-Fi 70s", "Façade alu brossé, noir, orange ampli, vu-mètre",
                colors = scheme(true, 0xFF121212, 0xFFEEEEEE, 0xFF9A9A9A, 0xFF1C1C1C, 0xFF222222, 0xFFFF7A1A, Color(0xFF111111)),
                title = TextStyle(fontFamily = Oswald, fontWeight = FontWeight.SemiBold, fontSize = 34.sp, letterSpacing = 3.sp),
                titleUpper = true,
                section = TextStyle(fontFamily = Oswald, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = 2.5.sp),
                sectionUpper = true,
                row = TextStyle(fontFamily = Oswald, fontWeight = FontWeight.Normal, fontSize = 17.sp, letterSpacing = 1.5.sp), rowUpper = true,
                header = HeaderSpec(Color(0xFF1A1A1A), Color(0xFF333333), Color(0xFFD9D9D6), padBottom = 10.dp, draw = {
                    drawRect(Brush.verticalGradient(listOf(Color(0xFFD9D9D6), Color(0xFFB5B5B1))))
                    var y = 0f; val step = 3.dp.toPx()
                    while (y < size.height) { drawRect(Color.White.copy(alpha = 0.18f), Offset(0f, y), Size(size.width, 1f)); y += step }
                    bottomLine(Color(0xFFFF7A1A), 3.dp)
                }, deco = {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 4.dp).height(8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(24) { i ->
                            Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(1.dp))
                                .background(if (i < 15) Color(0xFFFF7A1A) else Color(0xFF2A2A2A)))
                        }
                    }
                }),
                cover = RoundedCornerShape(2.dp), coverRing = Color(0xFF2C2C2C),
                card = Color(0xFF1C1C1C), cardBorder = Color(0xFF2E2E2E), cardShape = RoundedCornerShape(4.dp),
                mini = Color(0xFF1C1C1C), miniBorder = Color(0xFF2E2E2E), miniShape = RoundedCornerShape(4.dp), miniCover = 2.dp,
                nav = Color(0xFF0B0B0B), navContent = Color(0xFF777777), navSelected = Color(0xFFFF7A1A), navTop = Color(0xFF262626),
                navLabel = TextStyle(fontFamily = Oswald, fontWeight = FontWeight.Normal, letterSpacing = 1.sp), navUpper = true,
            ),
            SillonStyle(
                "pochette", "Pochette", "Papier crème, encre noire, rouge — style magazine",
                colors = scheme(false, 0xFFF2EBDD, 0xFF1B1714, 0xFF6F655A, 0xFFFFFAF0, 0xFFD6CBB7, 0xFFC8202F),
                title = TextStyle(fontFamily = DmSerif, fontWeight = FontWeight.Normal, fontSize = 42.sp, letterSpacing = (-0.5).sp),
                section = TextStyle(fontFamily = DmSerif, fontWeight = FontWeight.Normal, fontSize = 23.sp),
                row = TextStyle(fontFamily = DmSerif, fontWeight = FontWeight.Normal, fontSize = 20.sp),
                header = HeaderSpec(Color(0xFF1B1714), Color(0xFF6F655A), Color.Transparent, padBottom = 6.dp, draw = {
                    val m = 20.dp.toPx()
                    drawRect(Color(0xFF1B1714), Offset(m, size.height - 2.dp.toPx()), Size(size.width - 2 * m, 2.dp.toPx()))
                }),
                cover = RectangleShape, coverHard = Color(0x2E1B1714),
                card = Color(0xFFFFFAF0), cardBorder = Color(0xFF1B1714), cardBorderWidth = 1.5.dp, cardShape = RectangleShape,
                mini = Color(0xFF1B1714), miniContent = Color(0xFFF2EBDD), miniSub = Color(0xFFB9AD9C), miniShape = RectangleShape, miniCover = 0.dp,
                nav = Color(0xFFF2EBDD), navContent = Color(0xFF7A6F63), navSelected = Color(0xFFC8202F), navTop = Color(0xFF1B1714), navTopWidth = 2.dp,
            ),
            SillonStyle(
                "cassette", "Cassette 80s", "Plastique beige et brun, bandes arc-en-ciel",
                colors = scheme(false, 0xFFE9DFCC, 0xFF2A2420, 0xFF7B6D60, 0xFFFFFAF0, 0xFFCDBFA6, 0xFFD9352B),
                title = TextStyle(fontFamily = Righteous, fontWeight = FontWeight.Normal, fontSize = 36.sp, letterSpacing = 1.sp),
                section = TextStyle(fontFamily = Righteous, fontWeight = FontWeight.Normal, fontSize = 19.sp),
                row = TextStyle(fontFamily = Righteous, fontWeight = FontWeight.Normal, fontSize = 17.sp),
                divider = Color(0xFFCDBFA6), dividerWidth = 2.dp,
                header = HeaderSpec(Color(0xFFF1E7D2), Color(0xFFCBBDA3), Color(0xFF3A332D), padBottom = 20.dp, draw = {
                    drawRect(Color(0xFF3A332D))
                    val band = 3.dp.toPx()
                    listOf(0xFFF6A21A, 0xFFEF6A1F, 0xFFD9352B, 0xFF8F2A5C).forEachIndexed { i, c ->
                        drawRect(Color(c), Offset(0f, size.height - band * (4 - i)), Size(size.width, band))
                    }
                }),
                cover = RoundedCornerShape(6.dp), coverRing = Color(0xFFFFFAF0), coverRingWidth = 3.dp, coverShadow = 3.dp,
                card = Color(0xFFFFFAF0), cardBorder = Color(0xFFB9A98F), cardBorderWidth = 2.dp, cardShape = RoundedCornerShape(10.dp),
                mini = Color(0xFF3A332D), miniContent = Color(0xFFF1E7D2), miniSub = Color(0xFFB8A990), miniShape = RoundedCornerShape(10.dp),
                nav = Color(0xFF3A332D), navContent = Color(0xFFB8A990), navSelected = Color(0xFFF6A21A),
            ),
            SillonStyle(
                "jukebox", "Juke-box 50s", "Rouge diner, chrome, néon rose et cyan, pochettes rondes",
                colors = scheme(true, 0xFF1A0D12, 0xFFFBEFE3, 0xFFD9B9A8, 0xFF2A1219, 0xFF3A1C25, 0xFF66E3FF, Color(0xFF1A0D12)),
                title = TextStyle(fontFamily = Pacifico, fontWeight = FontWeight.Normal, fontSize = 38.sp, color = Color(0xFFFFF4E0),
                    shadow = glow(Color(0xCCFF6EAA))),
                section = TextStyle(fontFamily = Pacifico, fontWeight = FontWeight.Normal, fontSize = 21.sp, color = Color(0xFFFF8FC0),
                    shadow = glow(Color(0x80FF5096), 20f)),
                header = HeaderSpec(Color(0xFFFFF4E0), Color(0xFFF3C9C9), Color(0xFF5E0A18), padBottom = 14.dp, draw = {
                    val c = Offset(size.width / 2, size.height * 1.2f)
                    drawRect(Brush.radialGradient(listOf(Color(0xFFB3132B), Color(0xFF5E0A18)), c, size.width * 0.75f))
                    bottomLine(Color(0xFF99AAAA), 2.dp)
                    bottomLine(Color(0xFFE8E8E8), 4.dp, 2.dp.toPx())
                }),
                cover = CircleShape, coverRing = Color(0xFFC9C9C9), coverRingWidth = 2.dp,
                card = Color(0xFF2A1219), cardBorder = Color(0xFFC9C9C9), cardBorderWidth = 2.dp, cardShape = RoundedCornerShape(30.dp),
                mini = Color(0xFF2A1219), miniBorder = Color(0xFFC9C9C9), miniShape = RoundedCornerShape(30.dp), miniCover = 22.dp,
                nav = Color(0xFF12080C), navContent = Color(0xFFAA8888), navSelected = Color(0xFF66E3FF), navTop = Color(0xFFB3132B), navTopWidth = 3.dp,
            ),
            SillonStyle(
                "studio", "Studio", "Console de mixage la nuit, LED vert menthe, faders",
                colors = scheme(true, 0xFF0F1720, 0xFFDDE6EE, 0xFF7F93A5, 0xFF18222D, 0xFF1F2B37, 0xFF2EE6A6, Color(0xFF0F1720)),
                title = TextStyle(fontFamily = PlexMono, fontWeight = FontWeight.Normal, fontSize = 28.sp, letterSpacing = 1.sp, color = Color(0xFFE8F1F8)),
                titleDot = Color(0xFF2EE6A6),
                section = TextStyle(fontFamily = PlexMono, fontWeight = FontWeight.Normal, fontSize = 13.sp, letterSpacing = 2.sp, color = Color(0xFF8FA3B5)),
                sectionUpper = true,
                row = TextStyle(fontFamily = PlexMono, fontWeight = FontWeight.Normal, fontSize = 16.sp),
                header = HeaderSpec(Color(0xFFE8F1F8), Color(0xFF7F93A5), Color(0xFF18222D), padBottom = 12.dp, draw = {
                    drawRect(Color(0xFF18222D)); bottomLine(Color(0xFF2A3846), 1.dp)
                }, deco = {
                    Row(Modifier.padding(start = 24.dp, bottom = 2.dp).height(26.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.Bottom) {
                        listOf(0.55f, 0.8f, 0.35f, 0.65f, 0.9f, 0.45f, 0.7f, 0.3f).forEach { f ->
                            Box(Modifier.width(6.dp).height(26.dp)) {
                                Box(Modifier.align(Alignment.Center).width(6.dp).height(26.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF2A3846)))
                                Box(Modifier.offset(x = (-4).dp, y = (21 * (1 - f)).dp).size(14.dp, 5.dp).clip(RoundedCornerShape(1.dp))
                                    .background(Color(0xFF2EE6A6)))
                            }
                        }
                    }
                }),
                cover = RoundedCornerShape(6.dp),
                card = Color(0xFF18222D), cardBorder = Color(0xFF2A3846), cardShape = RoundedCornerShape(8.dp),
                mini = Color(0xFF18222D), miniBorder = Color(0xFF2A3846), miniShape = RoundedCornerShape(8.dp), miniCover = 4.dp,
                nav = Color(0xFF0B1118), navContent = Color(0xFF6B7F91), navSelected = Color(0xFF2EE6A6), navTop = Color(0xFF2A3846),
                navLabel = TextStyle(fontFamily = PlexMono),
            ),
            SillonStyle(
                "velours", "Velours noir & or", "Noir profond à micro-sillons, or, italique élégante",
                colors = scheme(true, 0xFF0B0A0A, 0xFFEFE6D2, 0xFF9B917E, 0xFF141211, 0xFF221E17, 0xFFE4C27A, Color(0xFF0B0A0A)),
                title = TextStyle(fontFamily = Playfair, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Medium, fontSize = 40.sp, color = Color(0xFFE4C27A)),
                section = TextStyle(fontFamily = Playfair, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Medium, fontSize = 22.sp, color = Color(0xFFE4C27A)),
                row = TextStyle(fontFamily = Playfair, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Normal, fontSize = 19.sp),
                header = HeaderSpec(Color(0xFFE4C27A), Color(0xFF9B917E), Color(0xFF0B0A0A), padBottom = 10.dp, draw = {
                    drawRect(Color(0xFF0B0A0A))
                    val c = Offset(size.width / 2, -0.8f * size.height)
                    val far = kotlin.math.hypot(size.width / 2, size.height * 1.8f)
                    var r = 0.8f * size.height; val step = 5.dp.toPx()
                    while (r < far) { drawCircle(Color(0xFF181514), r, c, style = Stroke(2.dp.toPx())); r += step }
                    bottomLine(Color(0xFFB8964F), 1.dp)
                }),
                cover = RoundedCornerShape(2.dp), coverRing = Color(0xFF3A3122), coverShadow = 10.dp,
                card = Color(0xFF141211), cardBorder = Color(0xFF3A3122), cardShape = RoundedCornerShape(2.dp),
                mini = Color(0xFF141211), miniBorder = Color(0x55B8964F), miniShape = RoundedCornerShape(30.dp), miniCover = 22.dp,
                nav = Color(0xFF080707), navContent = Color(0xFF7D745F), navSelected = Color(0xFFE4C27A), navTop = Color(0xFF2A241A),
            ),
            SillonStyle(
                "disquaire", "Disquaire", "Carton kraft, tampons machine à écrire, étiquettes jaunes",
                colors = scheme(false, 0xFFC9A676, 0xFF2B1F14, 0xFF5D4630, 0xFFE8D3AD, 0x4D2B1F14, 0xFFA3261B),
                title = TextStyle(fontFamily = SpecialElite, fontWeight = FontWeight.Normal, fontSize = 36.sp),
                titleStamp = true,
                section = TextStyle(fontFamily = SpecialElite, fontWeight = FontWeight.Normal, fontSize = 19.sp),
                sectionChip = Color(0xFF2B1F14), sectionChipText = Color(0xFFE8D3AD),
                row = TextStyle(fontFamily = SpecialElite, fontWeight = FontWeight.Normal, fontSize = 18.sp),
                divider = Color(0x4D2B1F14), dividerWidth = 2.dp,
                header = HeaderSpec(Color(0xFF2B1F14), Color(0xFF5D4630), Color.Transparent, draw = {}),
                cover = RoundedCornerShape(1.dp), coverHard = Color(0x592B1F14), priceTag = true,
                card = Color(0xFFE8D3AD), cardBorder = Color(0xFF2B1F14), cardBorderWidth = 2.dp, cardShape = RectangleShape,
                mini = Color(0xFF2B1F14), miniContent = Color(0xFFE8D3AD), miniSub = Color(0xFFA88F6B), miniShape = RectangleShape, miniCover = 1.dp,
                nav = Color(0xFF2B1F14), navContent = Color(0xFFA88F6B), navSelected = Color(0xFFF4E04D),
                navLabel = TextStyle(fontFamily = SpecialElite),
            ),
            SillonStyle(
                "synthwave", "Synthwave", "Violet nuit, coucher de soleil rose, grille cyan, néon",
                colors = scheme(true, 0xFF140A2A, 0xFFF4E9FF, 0xFFB9A3D6, 0xFF22113F, 0xFF2E1A52, 0xFFFF7AD9, Color(0xFF140A2A)),
                title = TextStyle(fontFamily = Monoton, fontWeight = FontWeight.Normal, fontSize = 32.sp, color = Color(0xFFFFE3F6),
                    shadow = glow(Color(0xFFFF4FD8))),
                section = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold, fontSize = 17.sp, letterSpacing = 2.sp,
                    brush = Brush.horizontalGradient(listOf(Color(0xFFFF7AD9), Color(0xFF5FF0FF)))),
                sectionUpper = true,
                row = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Medium, fontSize = 18.sp),
                header = HeaderSpec(Color(0xFFFFE3F6), Color(0xFFF0D2F0), Color(0xFF2A0F4F), padBottom = 34.dp, draw = {
                    drawRect(Brush.verticalGradient(0f to Color(0xFF2A0F4F), 0.7f to Color(0xFF561A6E), 1f to Color(0xFFFF5FA2)))
                    val cyan = Color(0xB350F0FF); val w = 1.5.dp.toPx()
                    val top = size.height - 30.dp.toPx(); val h = size.height - top
                    for (i in 0..5) { val y = top + h * (i / 5f) * (i / 5f); drawLine(cyan, Offset(0f, y), Offset(size.width, y), w) }
                    val mid = size.width / 2
                    for (k in -14..14) drawLine(cyan, Offset(mid + k * 14.dp.toPx(), top), Offset(mid + k * 44.dp.toPx(), size.height), w)
                }),
                cover = RoundedCornerShape(6.dp), coverShadow = 12.dp, coverShadowColor = Color(0xFFFF4FD8),
                card = Color(0xFF22113F), cardBorder = Color(0x66FF4FD8), cardShape = RoundedCornerShape(12.dp),
                mini = Color(0xFF22113F), miniBorder = Color(0x555FF0FF), miniShape = RoundedCornerShape(12.dp), miniCover = 6.dp,
                nav = Color(0xFF0D061C), navContent = Color(0xFF8A76A8), navSelected = Color(0xFFFF7AD9), navTop = Color(0x55FF4FD8),
            ),
            SillonStyle(
                "jazz", "Jazz graphique", "Aplats bleu, orange et noir, grosses capitales",
                colors = scheme(false, 0xFFF1EDE4, 0xFF111111, 0xFF555555, 0xFFE6E0D4, 0xFF111111, 0xFF1F4E9C),
                title = TextStyle(fontFamily = ArchivoBlack, fontWeight = FontWeight.Normal, fontSize = 42.sp, letterSpacing = (-1).sp),
                titleUpper = true,
                section = TextStyle(fontFamily = ArchivoBlack, fontWeight = FontWeight.Normal, fontSize = 18.sp), sectionUpper = true,
                row = TextStyle(fontFamily = ArchivoBlack, fontWeight = FontWeight.Normal, fontSize = 17.sp), rowUpper = true,
                divider = Color(0xFF111111), dividerWidth = 3.dp,
                header = HeaderSpec(Color.White, Color(0xFFCFE0FF), Color(0xFF1F4E9C), padBottom = 10.dp, draw = {
                    drawRect(Color(0xFF1F4E9C))
                    val r = 70.dp.toPx()
                    drawCircle(Color(0xFFF28C28), r, Offset(size.width + 40.dp.toPx(), size.height * 0.55f))
                    drawRect(Color(0xFF111111), Offset(size.width - 140.dp.toPx(), size.height * 0.55f), Size(r, r))
                }),
                cover = RectangleShape,
                card = Color(0xFF111111), cardShape = RectangleShape, cardContent = Color.White, cardSub = Color(0xFFBBBBBB),
                mini = Color(0xFF1F4E9C), miniContent = Color.White, miniSub = Color(0xFFCFE0FF), miniShape = RectangleShape, miniCover = 0.dp,
                nav = Color(0xFF111111), navContent = Color(0xFF999999), navSelected = Color(0xFFF28C28),
                navLabel = TextStyle(fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp), navUpper = true,
            ),
            SillonStyle(
                "scandinave", "Scandinave", "Chêne clair, crème, vert sauge, coins très arrondis",
                colors = scheme(false, 0xFFF6F2EA, 0xFF2F3A33, 0xFF7D857E, 0xFFFFFFFF, 0xFFE8E1D4, 0xFF6F8F72),
                title = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.ExtraBold, fontSize = 36.sp, color = Color(0xFF3C3326)),
                section = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp),
                row = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp),
                rowCard = Color.White,
                header = HeaderSpec(Color(0xFF3C3326), Color(0xFF6B5B44), Color(0xFFE3C9A0), padBottom = 10.dp, draw = {
                    drawRect(Brush.verticalGradient(listOf(Color(0xFFE3C9A0), Color(0xFFD8BB8D))))
                    var x = 0f; val step = 11.dp.toPx()
                    while (x < size.width) { drawRect(Color(0x12784F28), Offset(x, 0f), Size(3.dp.toPx(), size.height)); x += step }
                }),
                cover = RoundedCornerShape(16.dp),
                card = Color.White, cardShape = RoundedCornerShape(20.dp),
                mini = Color.White, miniShape = RoundedCornerShape(20.dp), miniCover = 10.dp,
                nav = Color(0xFFEFE8DC), navContent = Color(0xFF9A9B8F), navSelected = Color(0xFF6F8F72),
                navLabel = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.ExtraBold),
            ),
            SillonStyle(
                "platine", "Platine", "Alu de platine, points stroboscopiques, voyant rouge",
                colors = scheme(true, 0xFF1B1C1E, 0xFFE9E9EA, 0xFF9A9B9F, 0xFF242528, 0xFF2C2D30, 0xFFFF4040),
                title = TextStyle(fontFamily = Bebas, fontWeight = FontWeight.Normal, fontSize = 46.sp, letterSpacing = 4.sp),
                section = TextStyle(fontFamily = Bebas, fontWeight = FontWeight.Normal, fontSize = 23.sp, letterSpacing = 3.sp),
                row = TextStyle(fontFamily = Bebas, fontWeight = FontWeight.Normal, fontSize = 22.sp, letterSpacing = 2.5.sp),
                header = HeaderSpec(Color(0xFF111111), Color(0xFF333333), Color(0xFF9EA0A4), padBottom = 12.dp, draw = {
                    drawRect(Brush.linearGradient(0f to Color(0xFF8E9095), 0.4f to Color(0xFFC9CBCF), 1f to Color(0xFF7C7E83),
                        start = Offset.Zero, end = Offset(size.width, size.height)))
                    val c = Offset(size.width - 24.dp.toPx(), size.height * 0.45f)
                    drawCircle(Brush.radialGradient(listOf(Color(0x99FF2D2D), Color.Transparent), c, 14.dp.toPx()), 14.dp.toPx(), c)
                    drawCircle(Color(0xFFFF2D2D), 6.dp.toPx(), c)
                }, deco = {
                    Canvas(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(10.dp)) {
                        var x = 0f; val dot = 4.dp.toPx(); val step = 9.dp.toPx()
                        while (x < size.width) { drawRect(Color(0x8C222222), Offset(x, 0f), Size(dot, size.height)); x += step }
                    }
                }),
                cover = RoundedCornerShape(4.dp), coverRing = Color(0xFF3A3B3E),
                card = Color(0xFF26272A), cardBorder = Color(0xFF3A3B3E), cardShape = RoundedCornerShape(8.dp),
                mini = Color(0xFF26272A), miniBorder = Color(0xFF3A3B3E), miniShape = RoundedCornerShape(8.dp), miniCover = 4.dp,
                nav = Color(0xFF111214), navContent = Color(0xFF77787C), navSelected = Color(0xFFFF4040), navTop = Color(0xFF333333),
                navLabel = TextStyle(fontFamily = Bebas, fontSize = 14.sp, letterSpacing = 2.sp),
            ),
        )
    }
}

/** Status-bar icons: dark on a light title band, light on a dark one. */
fun SillonStyle.lightTop(systemDark: Boolean): Boolean = when {
    header != null && header.bar != Color.Transparent -> header.content.luminance() < 0.5f
    colors != null -> colors.background.luminance() > 0.5f
    else -> !systemDark
}

fun SillonStyle.lightBottom(systemDark: Boolean): Boolean =
    nav?.let { it.luminance() > 0.5f } ?: colors?.let { it.background.luminance() > 0.5f } ?: !systemDark

/** The band (behind the status bar too) that carries the big title of a screen. */
@Composable
fun ThemedHeader(content: @Composable ColumnScope.() -> Unit) {
    val h = LocalStyle.current.header
    val m = if (h != null) Modifier.fillMaxWidth().clipToBounds().drawBehind { h.draw(this) } else Modifier.fillMaxWidth()
    CompositionLocalProvider(LocalContentColor provides (h?.content ?: LocalContentColor.current)) {
        Column(m.statusBarsPadding().padding(bottom = if (h != null) (h.padBottom - 8.dp).coerceAtLeast(0.dp) else 0.dp)) {
            content()
            h?.deco?.invoke()
        }
    }
}

/** The big title in the style's font; shrinks itself rather than being cut. */
@Composable
fun StyledTitle(text: String) {
    val s = LocalStyle.current
    val base = MaterialTheme.typography.displaySmall
    var scale by remember(text, s.id) { mutableFloatStateOf(1f) }
    val t = if (s.titleUpper) text.uppercase(Locale.FRENCH) else text
    Row(verticalAlignment = Alignment.CenterVertically) {
        s.titleDot?.let {
            Box(Modifier.size(11.dp).clip(CircleShape).background(it))
            Spacer(Modifier.width(10.dp))
        }
        val ink = LocalContentColor.current
        val m = if (s.titleStamp) Modifier.padding(top = 10.dp, bottom = 6.dp, start = 2.dp).rotate(-2f)
            .border(3.dp, ink).padding(horizontal = 12.dp, vertical = 2.dp) else Modifier
        Text(t, style = base.copy(fontSize = base.fontSize * scale), maxLines = 1, softWrap = false, modifier = m,
            onTextLayout = { if (it.didOverflowWidth && scale > 0.45f) scale *= 0.9f })
    }
}

/** Little yellow sticker on the sleeves (Disquaire). */
@Composable
fun PriceTag(modifier: Modifier = Modifier) {
    Text("33 T", style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold), color = Color(0xFF2B1F14),
        modifier = modifier.rotate(8f).background(Color(0xFFF4E04D)).padding(horizontal = 6.dp, vertical = 2.dp))
}

@Composable
fun ThemePickerDialog(ctx: AppContext, onDismiss: () -> Unit) {
    val current by Themes.id
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
        title = { Text("Thème") },
        text = {
            LazyColumn(Modifier.heightIn(max = 520.dp)) {
                items(Themes.all, key = { it.id }) { s ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { Themes.set(ctx, s.id) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemeSwatch(s)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (s.titleUpper) s.name.uppercase(Locale.FRENCH) else s.name,
                                style = TextStyle(fontFamily = s.title.fontFamily, fontStyle = s.title.fontStyle,
                                    fontWeight = s.title.fontWeight ?: FontWeight.Bold, fontSize = 19.sp))
                            Text(s.blurb, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (s.id == current) Icon(Icons.Filled.Check, "Choisi", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        },
    )
}

@Composable
private fun ThemeSwatch(s: SillonStyle) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val bg = s.colors?.background ?: if (dark) Color.Black else Color.White
    val accent = s.navSelected ?: s.colors?.primary ?: Accent
    Canvas(Modifier.size(64.dp, 46.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, Color(0x33888888), RoundedCornerShape(8.dp))) {
        drawRect(bg)
        s.header?.takeIf { it.bar != Color.Transparent }?.let { h ->
            drawContext.canvas.save()
            drawContext.canvas.clipRect(0f, 0f, size.width, size.height * 0.6f)
            h.draw(this)
            drawContext.canvas.restore()
        }
        drawCircle(accent, 5.dp.toPx(), Offset(size.width - 11.dp.toPx(), size.height - 9.dp.toPx()))
        (s.card ?: s.colors?.surfaceVariant)?.let {
            drawRoundRect(it, Offset(6.dp.toPx(), size.height - 14.dp.toPx()), Size(size.width * 0.5f, 9.dp.toPx()),
                androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
        }
    }
}

/** Card behind "Reprendre" and similar blocks. */
fun Modifier.styledCard(s: SillonStyle, fallback: Color): Modifier {
    var m = this.clip(s.cardShape).background(s.card ?: fallback)
    if (s.cardBorder != null) m = m.border(s.cardBorderWidth, s.cardBorder, s.cardShape)
    return m
}
