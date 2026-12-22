package br.local.central

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** What the person chose to use. Teams and Outlook share the Central tab. */
enum class AppService(val title: String, val source: Source? = null) {
    Teams("Teams", Source.Teams), Outlook("Outlook", Source.Outlook), Code("T3 Code")
}

internal enum class WorkTab(val icon: Int) { Central(R.drawable.ic_status), Code(R.drawable.ic_code) }

@Composable
internal fun WorkTabs(selected: WorkTab, tabs: List<WorkTab>, attention: Boolean, select: (WorkTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    // The pill slides to the tab. Only drawing reads its place, so the bar is composed once per tap.
    val place = animateFloatAsState(tabs.indexOf(selected).toFloat(), tween(220, easing = CentralEase))
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.fillMaxWidth().selectableGroup().drawBehind {
        val pill = Size(60.dp.toPx(), 32.dp.toPx())
        val slot = size.width / tabs.size
        val center = slot * (place.value + 0.5f)
        drawRoundRect(colors.primary, Offset((if (mirrored) size.width - center else center) - pill.width / 2, 6.dp.toPx()),
            pill, CornerRadius(pill.height / 2))
    }) {
        tabs.forEachIndexed { index, tab ->
            val active = selected == tab
            val tint = if (active) colors.onBackground else colors.onSurfaceVariant
            Column(Modifier.weight(1f).selectable(active, interactionSource = null, indication = null, role = Role.Tab) { select(tab) }
                .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(60.dp, 32.dp), contentAlignment = Alignment.Center) {
                    // The icon turns black as the pill passes under it.
                    Icon(painterResource(tab.icon), { lerp(colors.onSurfaceVariant, colors.background, (1f - 4f * abs(place.value - index)).coerceAtLeast(0f)) },
                        null, Modifier.size(21.dp))
                    if (tab == WorkTab.Code && attention && !active)
                        Box(Modifier.align(Alignment.TopEnd).padding(end = 12.dp).size(8.dp).background(colors.primary, CircleShape))
                }
                Text(tab.name, Modifier.padding(top = 2.dp),
                    color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}
