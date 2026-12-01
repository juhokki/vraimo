package app.vraimo.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme as TvMaterialTheme
import androidx.tv.material3.darkColorScheme as tvDarkColorScheme

/** The CSS variables of web/src/styles.css. */
object VColors {
    val Bg = Color(0xFF0E0E10)
    val Surface = Color(0xFF18181B)
    val Surface2 = Color(0xFF26262C)
    val Border = Color(0xFF2F2F35)
    val Text = Color(0xFFEFEFF1)
    val Muted = Color(0xFFADADB8)
    val Primary = Color(0xFF9147FF)
    val PrimaryHover = Color(0xFF772CE8)
    val PrimaryText = Color.White
    val Danger = Color(0xFFEB0400)
    val Warn = Color(0xFFFFB31A)
    val Ok = Color(0xFF00C48C)
}

object VShapes {
    val Radius = RoundedCornerShape(6.dp)
    val Pill = RoundedCornerShape(percent = 50)
    val Badge = RoundedCornerShape(4.dp)
    val Sheet = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    val Dialog = RoundedCornerShape(16.dp)
}

object VType {
    val Body = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, color = VColors.Text)
    val Small = TextStyle(fontSize = 13.6.sp, lineHeight = 19.sp)
    val PageTitle = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
    val SectionTitle = TextStyle(fontSize = 17.6.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
    val DialogTitle = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
    val Label = TextStyle(fontSize = 14.4.sp, lineHeight = 20.sp, color = VColors.Muted)
    val Badge = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    val Strong = TextStyle(fontWeight = FontWeight.SemiBold)
}

/** True on Android TV; switches layouts, focus styling and the navigation shell. */
val LocalIsTv = staticCompositionLocalOf { false }

@Composable
fun VraimoTheme(isTv: Boolean, content: @Composable () -> Unit) {
    val m3 = darkColorScheme(
        primary = VColors.Primary,
        onPrimary = VColors.PrimaryText,
        primaryContainer = VColors.PrimaryHover,
        onPrimaryContainer = VColors.PrimaryText,
        secondary = VColors.Primary,
        onSecondary = VColors.PrimaryText,
        background = VColors.Bg,
        onBackground = VColors.Text,
        surface = VColors.Surface,
        onSurface = VColors.Text,
        surfaceVariant = VColors.Surface2,
        onSurfaceVariant = VColors.Muted,
        surfaceContainerLowest = VColors.Bg,
        surfaceContainerLow = VColors.Surface,
        surfaceContainer = VColors.Surface,
        surfaceContainerHigh = VColors.Surface,
        surfaceContainerHighest = VColors.Surface2,
        outline = VColors.Border,
        outlineVariant = VColors.Border,
        error = VColors.Danger,
        onError = Color.White,
    )
    val tv = tvDarkColorScheme(
        primary = VColors.Primary,
        onPrimary = VColors.PrimaryText,
        background = VColors.Bg,
        onBackground = VColors.Text,
        surface = VColors.Surface,
        onSurface = VColors.Text,
        surfaceVariant = VColors.Surface2,
        onSurfaceVariant = VColors.Muted,
        border = VColors.Border,
        error = VColors.Danger,
    )
    MaterialTheme(colorScheme = m3, typography = Typography()) {
        TvMaterialTheme(colorScheme = tv) {
            CompositionLocalProvider(
                LocalIsTv provides isTv,
                LocalContentColor provides VColors.Text,
                LocalTextStyle provides VType.Body,
                content = content,
            )
        }
    }
}
