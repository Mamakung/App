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

    // ---------- ซ่อนเฉพาะบางวัน (เลือกช่วงวันในปฏิทิน) ----------
    private const val DAY_KEY = "hidden_days" // แต่ละรายการ "epochDay|ชื่อไอคอน"
    private val dayState = MutableStateFlow<Map<Long, Set<String>>?>(null)
    private var dayShared: StateFlow<Map<Long, Set<String>>>? = null

    fun dayHidden(context: Context): Map<Long, Set<String>> =
        dayState.value ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(DAY_KEY, emptySet()).orEmpty()
            .mapNotNull { e -> e.split('|', limit = 2).takeIf { it.size == 2 }?.let { (d, k) -> d.toLongOrNull()?.let { it to k } } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
            .also { dayState.value = it }

    @Synchronized
    fun dayFlow(context: Context): StateFlow<Map<Long, Set<String>>> {
        val now = dayHidden(context)
        return dayShared ?: dayState.map { it.orEmpty() }
            .stateIn(kotlinx.coroutines.GlobalScope, SharingStarted.Eagerly, now).also { dayShared = it }
    }

    /** ซ่อน/โชว์ [keys] ในวัน [days] */
    fun setOnDays(context: Context, days: Collection<Long>, keys: Collection<String>, hide: Boolean) {
        val m = dayHidden(context).toMutableMap()
        days.forEach { d ->
            val cur = m[d].orEmpty()
            val next = if (hide) cur + keys else cur - keys.toSet()
            if (next.isEmpty()) m.remove(d) else m[d] = next
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(DAY_KEY, m.flatMap { (d, ks) -> ks.map { "$d|$it" } }.toSet()).apply()
        dayState.value = m
        runCatching { Widgets.refreshAll(context) }
    }

    /** รหัสกิจกรรม (ชื่อ + ไอคอน) ใช้ซ่อนทีละกิจกรรมในบางวัน */
    fun activityKey(title: String, iconKey: String) = "a:" + title.trim() + "|" + iconKey

    /** กิจกรรมนี้ต้องซ่อนไอคอนไหม: ซ่อนไอคอนทุกวัน / ซ่อนไอคอนนี้วันนั้น / ซ่อนกิจกรรมนี้วันนั้น */
    fun hides(global: Set<String>, day: Set<String>, title: String, iconKey: String): Boolean =
        iconKey in global || iconKey in day || activityKey(title, iconKey) in day

    /** ไอคอนทั้งหมดที่เลือกได้: ไอคอนในคลัง + ไอคอนของประเภทพื้นฐาน (ไม่ซ้ำ) */
    fun catalog(): List<Pair<String, Pair<String, ImageVector>>> {
        val out = LinkedHashMap<String, Pair<String, ImageVector>>()
        TaskKind.values().forEach { k -> out.putIfAbsent(key(k.icon()), k.label to k.icon()) }
        TaskIcons.all.forEach { out.putIfAbsent(it.key, it.label to it.vector) }
        return out.map { it.key to it.value }
    }
}

/** ไอคอนที่ซ่อนเฉพาะบางวัน: วัน (epochDay) → ชื่อไอคอน */
@Composable
fun rememberDayHiddenIcons(): Map<Long, Set<String>> {
    val ctx = LocalContext.current
    val flow = remember { CalendarIcons.dayFlow(ctx.applicationContext) }
    return flow.collectAsState().value
}

/**
 * เลือกไอคอนที่จะโชว์เฉพาะวันที่เลือก (จากการลากเลือกช่วงวันในปฏิทิน)
 * [items] = กิจกรรมในช่วง (null = กำลังโหลด)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayIconsSheet(
    rangeText: String,
    days: List<LocalDate>,
    items: List<Pair<LocalDate, com.example.smartscheduler.data.local.entity.ScheduleTaskEntity>>?,
    onDismiss: () -> Unit
) {
    val c = AppTheme.colors
    val ctx = LocalContext.current
    val global = rememberHiddenIcons()
    val perDay = rememberDayHiddenIcons()
    val catalog = remember { CalendarIcons.catalog().toMap() }
    // แยกตามกิจกรรม (ชื่อ + ไอคอน) → วันที่มีกิจกรรมนี้
    data class Entry(val key: String, val iconKey: String, val icon: ImageVector, val tint: androidx.compose.ui.graphics.Color, val label: String, val days: Set<Long>)
    val entries = buildList {
        val map = LinkedHashMap<String, Entry>()
        items.orEmpty().sortedWith(compareBy({ it.second.startMin }, { it.second.title })).forEach { (d, t) ->
            val v = t.iconVector()
            val ik = CalendarIcons.key(v)
            val label = t.title.trim().ifEmpty { catalog[ik]?.first ?: t.categoryLabel() }
            val k = CalendarIcons.activityKey(t.title, ik)
            val old = map[k]
            map[k] = old?.copy(days = old.days + d.toEpochDay()) ?: Entry(k, ik, v, t.accent(), label, setOf(d.toEpochDay()))
        }
        addAll(map.values)
    }
    val allDays = days.map { it.toEpochDay() }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(76.dp),
            modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text("ไอคอนที่โชว์ · $rangeText", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "แยกตามกิจกรรม · แตะเพื่อซ่อนหรือโชว์ไอคอน เฉพาะ ${days.size} วันที่เลือก วันอื่นไม่เปลี่ยน · กิจกรรมไม่หาย",
                        style = MaterialTheme.typography.bodySmall, color = c.muted
                    )
                    if (entries.isNotEmpty()) Row(Modifier.padding(top = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { CalendarIcons.setOnDays(ctx, allDays, entries.flatMap { listOf(it.key, it.iconKey) }, hide = false) }) { Text("โชว์ทั้งหมด") }
                        OutlinedButton(onClick = { CalendarIcons.setOnDays(ctx, allDays, entries.map { it.key }, hide = true) }) { Text("ซ่อนทั้งหมด") }
                    }
                }
            }
            when {
                items == null -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = c.ink) }
                }
                entries.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("วันที่เลือกยังไม่มีกิจกรรม", style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.padding(vertical = 16.dp))
                }
                else -> items(entries, key = { it.key }) { e ->
                    val everywhere = e.iconKey in global
                    // ซ่อนแบบเดิม (ทั้งไอคอนในวันนั้น) ก็นับว่าซ่อน
                    val hiddenDays = e.days.count { d -> perDay[d].orEmpty().let { e.key in it || e.iconKey in it } }
                    val hidden = everywhere || hiddenDays == e.days.size
                    IconToggle(
                        e.icon, e.label, hidden, tint = e.tint,
                        note = when {
                            everywhere -> "ซ่อนทุกวัน"
                            hiddenDays in 1 until e.days.size -> "ซ่อนบางวัน"
                            else -> null
                        },
                        enabled = !everywhere
                    ) {
                        // โชว์: เอาทั้งรหัสกิจกรรมและรหัสไอคอนแบบเดิมออก
                        CalendarIcons.setOnDays(ctx, e.days, if (hidden) listOf(e.key, e.iconKey) else listOf(e.key), hide = !hidden)
                    }
                }
            }
            if (global.isNotEmpty() && entries.any { it.key in global }) item(span = { GridItemSpan(maxLineSpan) }) {
                Text("ไอคอนที่ \"ซ่อนทุกวัน\" เปิดได้ที่ ตั้งค่า > ไอคอนในปฏิทิน", style = MaterialTheme.typography.labelSmall, color = c.muted, modifier = Modifier.padding(top = 6.dp))
            }
        }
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
private fun IconToggle(icon: ImageVector, label: String, hidden: Boolean, note: String? = null, enabled: Boolean = true, tint: androidx.compose.ui.graphics.Color? = null, onClick: () -> Unit) {
    val c = AppTheme.colors
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, role = Role.Switch, onClick = onClick).padding(vertical = 6.dp)
            .semantics { contentDescription = label; stateDescription = if (hidden) "ซ่อน" else "โชว์" },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (hidden) c.ground else if (tint != null) tint.copy(alpha = 0.18f) else c.ink)
                    .border(1.dp, c.line, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) { Icon(icon, contentDescription = null, tint = if (hidden) c.muted else tint ?: c.surface, modifier = Modifier.size(24.dp).alpha(if (hidden) 0.5f else 1f)) }
            if (hidden) Box(
                Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp).size(20.dp).clip(CircleShape).background(c.surface).border(1.dp, c.line, CircleShape),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Filled.VisibilityOff, contentDescription = null, tint = c.muted, modifier = Modifier.size(13.dp)) }
        }
        Text(
            label, style = MaterialTheme.typography.labelSmall, color = if (hidden) c.muted else c.ink,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 3.dp)
        )
        if (note != null) Text(note, style = MaterialTheme.typography.labelSmall, color = c.muted, maxLines = 1)
    }
}
