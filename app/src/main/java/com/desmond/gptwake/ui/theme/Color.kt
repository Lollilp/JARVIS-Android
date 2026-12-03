package com.desmond.gptwake.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Brand seed. A warm coral, chosen because the launcher icon has to hold its own against whatever
 * the system palette happens to be — on the reference tablet that is a blue (#3678FF), and a blue
 * icon would disappear into it.
 *
 * This is also the seed the launcher icon and splash screen are drawn from, so changing it means
 * changing `res/values/colors.xml` to match.
 */
val BrandSeed = Color(0xFFFF6A3D)

/**
 * Fallback schemes for when dynamic colour is unavailable.
 *
 * Note that at `minSdk 32` every supported device has dynamic colour, so these are unreachable in
 * production today. They are kept because they make `@Preview` deterministic and because they cost
 * nothing if the floor is ever lowered.
 */
val BrandLightScheme = lightColorScheme(
    primary = Color(0xFF8F4C33),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDBCF),
    onPrimaryContainer = Color(0xFF3A0B00),
    secondary = Color(0xFF77574C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDBCF),
    onSecondaryContainer = Color(0xFF2C150D),
    tertiary = Color(0xFF6C5D2F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF5E1A7),
    onTertiaryContainer = Color(0xFF231B00),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFFF8F6),
    onBackground = Color(0xFF231917),
    surface = Color(0xFFFFF8F6),
    onSurface = Color(0xFF231917),
    surfaceVariant = Color(0xFFF5DED8),
    onSurfaceVariant = Color(0xFF53433F),
    outline = Color(0xFF85736E),
    outlineVariant = Color(0xFFD8C2BC),
)

val BrandDarkScheme = darkColorScheme(
    primary = Color(0xFF64DAFF), onPrimary = Color(0xFF05202E),
    primaryContainer = Color(0xFF0C273B), onPrimaryContainer = Color(0xFFC2F0FF),
    secondary = Color(0xFFA7C7DD), onSecondary = Color(0xFF092538),
    secondaryContainer = Color(0xFF122A3A), onSecondaryContainer = Color(0xFFDCEFFF),
    tertiary = Color(0xFF6CF4D3), onTertiary = Color(0xFF00382E),
    tertiaryContainer = Color(0xFF113634), onTertiaryContainer = Color(0xFFB6FFEB),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF4B2028), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF050D16), onBackground = Color(0xFFE4F4FF),
    surface = Color(0xFF07121D), onSurface = Color(0xFFE4F4FF),
    surfaceVariant = Color(0xFF173042), onSurfaceVariant = Color(0xFFB9D0E0),
    outline = Color(0xFF527F98), outlineVariant = Color(0xFF23465C),
    surfaceContainerLowest = Color(0xFF050D16),
    surfaceContainerLow = Color(0xFF0C1B29),
    surfaceContainer = Color(0xFF102231),
    surfaceContainerHigh = Color(0xFF132938),
    surfaceContainerHighest = Color(0xFF193244),
)
