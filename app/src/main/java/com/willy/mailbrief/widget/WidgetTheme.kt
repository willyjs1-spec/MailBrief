package com.willy.mailbrief.widget

import androidx.compose.ui.graphics.Color
import androidx.glance.color.ColorProvider as dayNight
import com.willy.mailbrief.data.Priority

/** Elegant navy + magenta palette with true light/dark twins (contrast >= 4.5:1 for small text). */
object WidgetTheme {
    val ground = dayNight(Color(0xFFF6F7FB), Color(0xFF0D1526))
    val card = dayNight(Color(0xFFFFFFFF), Color(0xFF17233B))
    val hero = dayNight(Color(0xFF0E2841), Color(0xFF1F3156))
    val onHero = dayNight(Color(0xFFFFFFFF), Color(0xFFFFFFFF))
    val onHeroSoft = dayNight(Color(0xFFB9C6DE), Color(0xFFB9C6DE))
    val ink = dayNight(Color(0xFF0E2841), Color(0xFFEEF2FA))
    val soft = dayNight(Color(0xFF56657F), Color(0xFF9DABC4))
    val line = dayNight(Color(0xFFE6E9F1), Color(0xFF26324C))
    val accent = dayNight(Color(0xFFC80076), Color(0xFFFF5CB8))
    val accentOnHero = dayNight(Color(0xFFFF6CC0), Color(0xFFFF7CC6))
    val approval = dayNight(Color(0xFF5B3FD6), Color(0xFFB3A6FF))
    val medium = dayNight(Color(0xFFB45309), Color(0xFFF5B54A))
    val low = dayNight(Color(0xFFA3ADC0), Color(0xFF4A5672))

    fun priority(p: Priority) = when (p) {
        Priority.HIGH -> accent
        Priority.MEDIUM -> medium
        Priority.LOW -> low
    }
}
