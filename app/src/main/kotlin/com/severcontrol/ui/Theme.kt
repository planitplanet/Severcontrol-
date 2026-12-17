package com.severcontrol.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Orange = Color(0xFFE57000)
private val Dark = darkColorScheme(
    primary = Color(0xFFFFB77C), onPrimary = Color(0xFF4D2600), primaryContainer = Color(0xFF6E3900),
    background = Color(0xFF121416), surface = Color(0xFF121416), surfaceVariant = Color(0xFF282A2D),
    surfaceContainer = Color(0xFF1E2023), error = Color(0xFFFFB4AB),
)
private val Light = lightColorScheme(primary = Orange)

val Running = Color(0xFF4CAF50)
val Stopped = Color(0xFF9E9E9E)
val Failed = Color(0xFFF44336)

@Composable
fun SeverTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
