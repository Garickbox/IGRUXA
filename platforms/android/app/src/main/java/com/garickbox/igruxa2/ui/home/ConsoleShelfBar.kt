package com.garickbox.igruxa2.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.garickbox.igruxa2.GamePlatform
import com.garickbox.igruxa2.catalog.CatalogFilterState
import com.garickbox.igruxa2.navigation.AppRoute
import com.garickbox.igruxa2.navigation.UiNavigator

@Composable
fun ConsoleShelfBar(
    selected: GamePlatform?,
    counts: Map<GamePlatform, Int>,
    totalCount: Int,
    onSelect: (GamePlatform?) -> Unit,
) {
    val ordered = listOf(
        GamePlatform.PS2,
        GamePlatform.PS1,
        GamePlatform.NES,
        GamePlatform.SEGA_MD,
        GamePlatform.SNES,
        GamePlatform.GBA,
        GamePlatform.N64,
        GamePlatform.NDS,
        GamePlatform.PSP,
        GamePlatform.ARCADE,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShelfChip(
            label = "Все ($totalCount)",
            accent = Color(0xFF38BDF8),
            selected = selected == null,
            onClick = { onSelect(null) },
        )
        ordered.forEach { platform ->
            val count = counts[platform] ?: 0
            if (count > 0 || selected == platform || platform == GamePlatform.PS2 || platform == GamePlatform.PS1) {
                ShelfChip(
                    label = if (count > 0) "${platform.shelfTitle} ($count)" else platform.shelfTitle,
                    accent = Color(platform.accentArgb),
                    selected = selected == platform,
                    onClick = { onSelect(if (selected == platform) null else platform) },
                )
            }
        }
        val catalogTarget = selected?.takeIf { it != GamePlatform.PS2 }
        if (catalogTarget != null) {
            Surface(
                onClick = {
                    CatalogFilterState.pendingSystem = catalogTarget.consoleSystem()
                    UiNavigator.navigate(AppRoute.Catalog)
                },
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF14532D),
                border = BorderStroke(1.dp, Color(0xFF22C55E)),
            ) {
                Text(
                    text = "Каталог ${catalogTarget.shelfTitle} →",
                    color = Color(0xFFDCFCE7),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        } else {
            Surface(
                onClick = { UiNavigator.navigate(AppRoute.Catalog) },
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF0F172A),
                border = BorderStroke(1.dp, Color(0xFF334155)),
            ) {
                Text(
                    text = "Каталог →",
                    color = Color(0xFF93C5FD),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }
    }
}

@Composable
private fun ShelfChip(
    label: String,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) accent.copy(alpha = 0.24f) else Color(0xFF0F172A).copy(alpha = 0.85f),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) accent else Color(0xFF334155)),
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFFCBD5E1),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}
