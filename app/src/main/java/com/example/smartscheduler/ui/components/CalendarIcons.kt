package com.example.smartscheduler.ui.components

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.smartscheduler.data.local.dao.CategoryDao
import com.example.smartscheduler.data.local.dao.ScheduleDao
import com.example.smartscheduler.data.session.CurrentUser
import com.example.smartscheduler.domain.model.TaskKind
import com.example.smartscheduler.ui.theme.AppTheme
import com.example.smartscheduler.widget.Widgets
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import java.time.LocalDate
import javax.inject.Inject

/**
 * ไอคอนที่ซ่อนไว้ในปฏิทินรายเดือนและวิดเจ็ต (เก็บเป็นชื่อไอคอน)
 * ซ่อนแล้วกิจกรรมยังอยู่ แค่ไม่แสดงไอคอนใต้วันที่
 */
object CalendarIcons {
    private const val PREFS = "calendar_icons"
    private const val KEY = "hidden"
    private val state = MutableStateFlow<Set<String>?>(null)

    /** ชื่อไอคอน (ไอคอนที่เหมือนกันได้ชื่อเดียวกัน เช่น หมวด "ทำงาน" กับประเภท "ทำงาน") */
    fun key(v: ImageVector): String = TaskIcons.all.firstOrNull { it.vector === v }?.key ?: v.name

    fun hidden(context: Context): Set<String> =
        state.value ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY, emptySet()).orEmpty().toSet().also { state.value = it }

    private var shared: StateFlow<Set<String>>? = null

    @Synchronized
    fun flow(context: Context): StateFlow<Set<String>> {
        val now = hidden(context)
        return shared ?: state.map { it.orEmpty() }
            .stateIn(kotlinx.coroutines.GlobalScope, SharingStarted.Eagerly, now).also { shared = it }
    }

    fun set(context: Context, hidden: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY, hidden).apply()
        state.value = hidden
        runCatching { Widgets.refreshAll(context) }
    }

    /** ไอคอนทั้งหมดที่เลือกได้: ไอคอนในคลัง + ไอคอนของประเภทพื้นฐาน (ไม่ซ้ำ) */
    fun catalog(): List<Pair<String, Pair<String, ImageVector>>> {
        val out = LinkedHashMap<String, Pair<String, ImageVector>>()
        TaskKind.values().forEach { k -> out.putIfAbsent(key(k.icon()), k.label to k.icon()) }
        TaskIcons.all.forEach { out.putIfAbsent(it.key, it.label to it.vector) }
        return out.map { it.key to it.value }
    }
}

/** ชุดไอคอนที่ซ่อนอยู่ (อัปเดตทันทีเมื่อเปลี่ยน) */
@Composable
fun rememberHiddenIcons(): Set<String> {
    val ctx = LocalContext.current
    val flow = remember { CalendarIcons.flow(ctx.applicationContext) }
    return flow.collectAsState().value
}

@HiltViewModel
class CalendarIconsViewModel @Inject constructor(
    scheduleDao: ScheduleDao,
    categoryDao: CategoryDao,
    user: CurrentUser
) : ViewModel() {
    /** ไอคอนที่กิจกรรม (ย้อนหลัง/ล่วงหน้า 1 ปี) และหมวดใช้อยู่ */
    val inUse: StateFlow<Set<String>> = run {
        val today = LocalDate.now()
        combine(
            scheduleDao.observeRange(user.uid, today.minusYears(1).toEpochDay(), today.plusYears(1).toEpochDay()),
            categoryDao.observe(user.uid)
        ) { days, cats ->
            val byId = cats.associateBy { it.categoryId }
            val keys = HashSet<String>()
            days.forEach { d ->
                d.tasks.forEach { t ->
                    val cat = t.categoryId?.let { byId[it] }
                    val v = (TaskIcons.find(t.icon) ?: TaskIcons.find(cat?.icon))?.vector ?: TaskKind.from(t.kind).icon()
                    keys += CalendarIcons.key(v)
                }
            }
            cats.forEach { c -> TaskIcons.find(c.icon)?.let { keys += it.key } }
            keys as Set<String>
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    }
}

/** หน้าต่างเลือกไอคอนที่จะโชว์/ซ่อนในปฏิทิน */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarIconsSheet(vm: CalendarIconsViewModel, onDismiss: () -> Unit) {
    val c = AppTheme.colors
    val ctx = LocalContext.current
    val hidden = rememberHiddenIcons()
    val inUse by vm.inUse.collectAsState()
    val all = remember { CalendarIcons.catalog() }
    val used = all.filter { it.first in inUse }
    val others = all.filterNot { it.first in inUse }
    fun toggle(k: String) = CalendarIcons.set(ctx, if (k in hidden) hidden - k else hidden + k)

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(76.dp),
            modifier = Modifier.fillMaxWidth().heightIn(max = 620.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text("ไอคอนในปฏิทิน", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "แตะไอคอนเพื่อซ่อนหรือโชว์ ใต้วันที่ในปฏิทินรายเดือนและวิดเจ็ต · กิจกรรมไม่หาย แค่ไม่โชว์ไอคอน",
                        style = MaterialTheme.typography.bodySmall, color = c.muted
                    )
                    Row(Modifier.padding(top = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { CalendarIcons.set(ctx, emptySet()) }, enabled = hidden.isNotEmpty()) { Text("โชว์ทั้งหมด") }
                        OutlinedButton(onClick = { CalendarIcons.set(ctx, all.map { it.first }.toSet()) }) { Text("ซ่อนทั้งหมด") }
                    }
                    if (hidden.isNotEmpty()) Text("ซ่อนอยู่ ${hidden.count { k -> all.any { it.first == k } }} ไอคอน", style = MaterialTheme.typography.labelMedium, color = c.muted)
                }
            }
            if (used.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { Text("ใช้อยู่ในกิจกรรม", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
                items(used, key = { "u" + it.first }) { (k, v) -> IconToggle(v.second, v.first, k in hidden) { toggle(k) } }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Text(if (used.isEmpty()) "ไอคอนทั้งหมด" else "ไอคอนอื่น", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
            items(others, key = { "o" + it.first }) { (k, v) -> IconToggle(v.second, v.first, k in hidden) { toggle(k) } }
        }
    }
}

@Composable
private fun IconToggle(icon: ImageVector, label: String, hidden: Boolean, onClick: () -> Unit) {
    val c = AppTheme.colors
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).clickable(role = Role.Switch, onClick = onClick).padding(vertical = 6.dp)
            .semantics { contentDescription = label; stateDescription = if (hidden) "ซ่อน" else "โชว์" },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (hidden) c.ground else c.ink)
                    .border(1.dp, c.line, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) { Icon(icon, contentDescription = null, tint = if (hidden) c.muted else c.surface, modifier = Modifier.size(24.dp).alpha(if (hidden) 0.5f else 1f)) }
            if (hidden) Box(
                Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp).size(20.dp).clip(CircleShape).background(c.surface).border(1.dp, c.line, CircleShape),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Filled.VisibilityOff, contentDescription = null, tint = c.muted, modifier = Modifier.size(13.dp)) }
        }
        Text(
            label, style = MaterialTheme.typography.labelSmall, color = if (hidden) c.muted else c.ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 3.dp)
        )
    }
}
