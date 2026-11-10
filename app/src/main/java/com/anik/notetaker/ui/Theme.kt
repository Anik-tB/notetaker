package com.anik.notetaker.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF2F5BEA),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE5FF),
    onPrimaryContainer = Color(0xFF0B1F66),
    secondary = Color(0xFF5B5F72),
    secondaryContainer = Color(0xFFE1E2EC),
    background = Color(0xFFF4F2EE),
    surface = Color(0xFFFBFAF7),
    surfaceVariant = Color(0xFFE9E7E2),
    surfaceContainer = Color(0xFFF0EEEA),
    surfaceContainerHigh = Color(0xFFEAE8E3),
    outline = Color(0xFFB9B7B1),
    outlineVariant = Color(0xFFDAD8D2),
    error = Color(0xFFD93025),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9DB3FF),
    onPrimary = Color(0xFF0B1F66),
    primaryContainer = Color(0xFF243A8F),
    onPrimaryContainer = Color(0xFFDDE5FF),
    background = Color(0xFF17181B),
    surface = Color(0xFF1E1F23),
    surfaceVariant = Color(0xFF2A2C31),
    surfaceContainer = Color(0xFF222328),
    surfaceContainerHigh = Color(0xFF2A2B30),
    outline = Color(0xFF5C5E66),
    outlineVariant = Color(0xFF3A3C42),
)

@Composable
fun NoteTheme(mode: Int, content: @Composable () -> Unit) {
    val dark = when (mode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
