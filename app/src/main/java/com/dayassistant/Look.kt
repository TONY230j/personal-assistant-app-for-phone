package com.dayassistant

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow

enum class Look(val label: String) { SYSTEM("Same as phone"), LIGHT("Light"), DARK("Dark"), BLACK("Black") }

/** The space you have open. null = All. */
object Spaces {
    val now = MutableStateFlow<Space?>(null)
    private fun prefs(c: Context) = c.getSharedPreferences("look", Context.MODE_PRIVATE)
    fun load(c: Context) { now.value = Space.entries.find { it.name == prefs(c).getString("space", null) } }
    fun set(c: Context, s: Space?) { prefs(c).edit().putString("space", s?.name).apply(); now.value = s }
}

object Looks {
    val now = MutableStateFlow(Look.SYSTEM)
    private fun prefs(c: Context) = c.getSharedPreferences("look", Context.MODE_PRIVATE)
    fun load(c: Context) { now.value = Look.entries.find { it.name == prefs(c).getString("look", null) } ?: Look.SYSTEM }
    fun set(c: Context, l: Look) { prefs(c).edit().putString("look", l.name).apply(); now.value = l }

    @Composable fun dark(l: Look) = l == Look.DARK || l == Look.BLACK || (l == Look.SYSTEM && isSystemInDarkTheme())

    /** Cards use surfaceContainer, the page uses background. */
    @Composable fun colors(l: Look): ColorScheme = when {
        !dark(l) -> lightColorScheme(primary = Color(0xFF0F5B4F), onPrimary = Color.White, secondaryContainer = Color(0xFFD5E8E2), onSecondaryContainer = Color(0xFF0A3B33),
            background = Color(0xFFF4F7F6), surface = Color(0xFFF4F7F6), surfaceContainer = Color.White, surfaceContainerHigh = Color.White, onSurface = Color(0xFF17211F), onBackground = Color(0xFF17211F),
            onSurfaceVariant = Color(0xFF51605C), error = Color(0xFFA3341F))
        else -> { val black = l == Look.BLACK; val page = if (black) Color.Black else Color(0xFF111917); val card = if (black) Color(0xFF111413) else Color(0xFF1C2624)
            darkColorScheme(primary = Color(0xFF7FD1BE), onPrimary = Color(0xFF00382F), secondaryContainer = Color(0xFF24453E), onSecondaryContainer = Color(0xFFCDEBE3),
                background = page, surface = page, surfaceContainer = card, surfaceContainerHigh = Color(0xFF26312E), onSurface = Color(0xFFE3EAE8), onBackground = Color(0xFFE3EAE8),
                onSurfaceVariant = Color(0xFFA9B8B4), error = Color(0xFFFFB3A3), outline = Color(0xFF7C8A86)) }
    }
}
