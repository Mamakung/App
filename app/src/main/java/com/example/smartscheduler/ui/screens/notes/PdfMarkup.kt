package com.example.smartscheduler.ui.screens.notes

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.smartscheduler.ui.theme.AppTheme
import kotlinx.serialization.Serializable
import kotlin.math.hypot

// ---------- ข้อมูลรอยขีดเขียน (พิกัดเป็นสัดส่วนของหน้า 0..1 จึงใช้ได้ทุกขนาดจอและตอนส่งออก) ----------

enum class MarkTool(val label: String) { PEN("ปากกา"), HIGHLIGHT("ไฮไลต์"), ERASER("ยางลบ"), TEXT("ข้อความ"), NOTE("โน้ต") }

@Serializable
data class MarkStroke(
    val page: Int,
    val highlight: Boolean,
    val color: Int,
    /** ความหนา เป็นสัดส่วนของความกว้างหน้า */
    val width: Float,
    /** x0,y0,x1,y1,… */
    val pts: List<Float>
)

@Serializable
data class MarkText(
    val id: Long,
    val page: Int,
    val x: Float,
    val y: Float,
    val text: String,
    val color: Int,
    /** ขนาดตัวอักษร เป็นสัดส่วนของความกว้างหน้า */
    val size: Float,
    /** true = โน้ตแปะ (กล่องสี), false = ข้อความบนหน้า */
    val sticky: Boolean
)

@Serializable
data class PdfMarks(val strokes: List<MarkStroke> = emptyList(), val texts: List<MarkText> = emptyList()) {
    fun isEmpty() = strokes.isEmpty() && texts.isEmpty()
    fun pages(): Set<Int> = (strokes.map { it.page } + texts.map { it.page }).toSet()
    fun hasPage(p: Int) = strokes.any { it.page == p } || texts.any { it.page == p }
}

/** สีให้เลือก 6 สี */
val MarkColors = listOf(0xFFF6D84A, 0xFF7FD6A4, 0xFFF59AB0, 0xFF2B44C4, 0xFFE0473A, 0xFF18302C).map { it.toInt() }

/** ช่วงขนาดของแต่ละเครื่องมือ (สัดส่วนของความกว้างหน้า) — แถบเลื่อน 0..1 */
fun markSize(tool: MarkTool, t: Float): Float = when (tool) {
    MarkTool.PEN -> 0.0025f + t * 0.010f
    MarkTool.HIGHLIGHT -> 0.012f + t * 0.040f
    MarkTool.ERASER -> 0.012f + t * 0.060f
    MarkTool.TEXT, MarkTool.NOTE -> 0.026f + t * 0.040f
}

// ---------- วาดรอย (ใช้ทั้งบนจอและตอนส่งออกเป็นไฟล์ PDF · synchronized เพราะส่งออกวาดจากอีกเธรด) ----------

object MarkPainter {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private fun blend(c: Int, toWhite: Float): Int {
        fun ch(v: Int) = (v + (255 - v) * toWhite).toInt().coerceIn(0, 255)
        return android.graphics.Color.rgb(ch(android.graphics.Color.red(c)), ch(android.graphics.Color.green(c)), ch(android.graphics.Color.blue(c)))
    }

    @Synchronized
    fun drawStroke(c: android.graphics.Canvas, s: MarkStroke, w: Float, h: Float) {
        if (s.pts.size < 2) return
        strokePaint.color = s.color
        strokePaint.alpha = if (s.highlight) 0x70 else 0xFF
        strokePaint.strokeWidth = (s.width * w).coerceAtLeast(1f)
        strokePaint.strokeCap = if (s.highlight) Paint.Cap.SQUARE else Paint.Cap.ROUND
        val p = Path()
        var px = s.pts[0] * w; var py = s.pts[1] * h
        p.moveTo(px, py)
        if (s.pts.size == 2) p.lineTo(px + 0.1f, py)
        var i = 2
        while (i + 1 < s.pts.size) {
            val x = s.pts[i] * w; val y = s.pts[i + 1] * h
            // เส้นโค้งผ่านจุดกึ่งกลาง ทำให้ลายเส้นเนียน
            p.quadTo(px, py, (px + x) / 2, (py + y) / 2)
            px = x; py = y; i += 2
        }
        p.lineTo(px, py)
        c.drawPath(p, strokePaint)
    }

    private fun stickyPad(w: Float) = w * 0.022f
    private fun stickyWidth(w: Float) = w * 0.44f

    @Synchronized
    private fun layout(t: MarkText, w: Float): StaticLayout {
        textPaint.textSize = (t.size * w).coerceAtLeast(6f)
        textPaint.color = if (t.sticky) 0xFF18302C.toInt() else t.color
        val maxW = if (t.sticky) stickyWidth(w) - stickyPad(w) * 2
        else ((1f - t.x) * w - 2f).coerceAtLeast(w * 0.15f)
        val text = t.text.ifEmpty { " " }
        return StaticLayout.Builder.obtain(text, 0, text.length, textPaint, maxW.toInt().coerceAtLeast(10))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
    }

    /** กรอบของข้อความ/โน้ต เป็นพิกเซล */
    @Synchronized
    fun bounds(t: MarkText, w: Float, h: Float): RectF {
        val l = layout(t, w)
        val x = t.x * w; val y = t.y * h
        return if (t.sticky) RectF(x, y, x + stickyWidth(w), y + l.height + stickyPad(w) * 2)
        else {
            var lw = 0f
            for (i in 0 until l.lineCount) lw = maxOf(lw, l.getLineWidth(i))
            RectF(x, y, x + lw.coerceAtLeast(8f), y + l.height)
        }
    }

    @Synchronized
    fun drawText(c: android.graphics.Canvas, t: MarkText, w: Float, h: Float) {
        val l = layout(t, w)
        val r = bounds(t, w, h)
        if (t.sticky) {
            val rad = w * 0.012f
            fill.color = 0x33000000
            c.drawRoundRect(RectF(r.left + rad * 0.4f, r.top + rad * 0.6f, r.right + rad * 0.4f, r.bottom + rad * 0.6f), rad, rad, fill)
            fill.color = blend(t.color, 0.55f)
            c.drawRoundRect(r, rad, rad, fill)
            c.save(); c.translate(r.left + stickyPad(w), r.top + stickyPad(w)); l.draw(c); c.restore()
        } else {
            c.save(); c.translate(r.left, r.top); l.draw(c); c.restore()
        }
    }

    @Synchronized
    fun draw(c: android.graphics.Canvas, marks: PdfMarks, page: Int, w: Float, h: Float, live: MarkStroke? = null, mapColor: ((Int) -> Int)? = null) {
        fun st(s: MarkStroke) = if (mapColor == null) s else s.copy(color = mapColor(s.color))
        marks.strokes.forEach { if (it.page == page) drawStroke(c, st(it), w, h) }
        live?.takeIf { it.page == page }?.let { drawStroke(c, st(it), w, h) }
        marks.texts.forEach { if (it.page == page) drawText(c, if (mapColor == null || it.sticky) it else it.copy(color = mapColor(it.color)), w, h) }
    }
}

/** ประวัติการแก้ (ย้อนกลับ/ทำซ้ำ) ใช้ร่วมกันทั้ง PDF และกระดานวาดในโน้ต — [onChange] เรียกทุกครั้งที่ต้องบันทึก */
class MarkHistory(initial: PdfMarks = PdfMarks(), private val onChange: (PdfMarks) -> Unit) {
    private val _marks = kotlinx.coroutines.flow.MutableStateFlow(initial)
    val marks: kotlinx.coroutines.flow.StateFlow<PdfMarks> = _marks
    private val undoStack = ArrayDeque<PdfMarks>()
    private val redoStack = ArrayDeque<PdfMarks>()
    private val _canUndo = kotlinx.coroutines.flow.MutableStateFlow(false)
    val canUndo: kotlinx.coroutines.flow.StateFlow<Boolean> = _canUndo
    private val _canRedo = kotlinx.coroutines.flow.MutableStateFlow(false)
    val canRedo: kotlinx.coroutines.flow.StateFlow<Boolean> = _canRedo
    private var pending: PdfMarks? = null

    private fun stacksChanged() { _canUndo.value = undoStack.isNotEmpty(); _canRedo.value = redoStack.isNotEmpty() }
    private fun push(old: PdfMarks) {
        undoStack.addLast(old); if (undoStack.size > 200) undoStack.removeFirst()
        redoStack.clear(); stacksChanged()
    }
    /** โหลดของเดิม (ล้างประวัติ ไม่บันทึก) */
    fun reset(m: PdfMarks) { _marks.value = m; undoStack.clear(); redoStack.clear(); stacksChanged() }
    /** เปลี่ยนแล้วจบในครั้งเดียว (เส้นใหม่ ข้อความใหม่) */
    fun commit(m: PdfMarks) { if (m == _marks.value) return; push(_marks.value); _marks.value = m; onChange(m) }
    /** เปลี่ยนต่อเนื่อง (ลบ/ลากย้าย): เริ่ม → อัปเดตหลายครั้ง → จบ = ย้อนกลับได้ทีเดียว */
    fun beginChange() { pending = _marks.value }
    fun setLive(m: PdfMarks) { _marks.value = m }
    fun endChange() {
        val old = pending ?: return
        pending = null
        if (old != _marks.value) { push(old); onChange(_marks.value) }
    }
    /** ยกเลิกการเปลี่ยนที่ค้างอยู่ (เช่น วางนิ้วที่สองเพื่อเลื่อนหน้า) */
    fun cancelChange() { pending?.let { _marks.value = it }; pending = null }
    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(_marks.value); _marks.value = prev; stacksChanged(); onChange(prev)
    }
    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(_marks.value); _marks.value = next; stacksChanged(); onChange(next)
    }
}

/** ชั้นรอยขีดเขียนวางทับหน้า PDF (โหมดอ่าน) */
@Composable
fun MarksOverlay(marks: PdfMarks, page: Int, modifier: Modifier = Modifier, live: MarkStroke? = null) {
    if (!marks.hasPage(page) && live == null) return
    Canvas(modifier.fillMaxSize()) {
        drawIntoCanvas { MarkPainter.draw(it.nativeCanvas, marks, page, size.width, size.height, live) }
    }
}

// ---------- หน้าขีดเขียน ----------


/** โหมดขีดเขียนของ PDF */
@Composable
fun PdfMarkupEditor(
    vm: PdfReaderViewModel,
    startPage: Int,
    filter: ColorFilter?,
    onDone: (page: Int) -> Unit
) {
    val ratios by vm.ratios.collectAsState()
    MarkEditor(
        history = vm.history,
        pages = ratios?.size ?: 0,
        startPage = startPage,
        ratioOf = { ratios?.getOrNull(it) ?: 1.4f },
        defaultTool = MarkTool.HIGHLIGHT,
        onDone = onDone
    ) { page, widthPx ->
        PageImage(vm, page, ratios?.getOrNull(page) ?: 1.4f, (widthPx * 1.5f).toInt(), filter, marks = null)
    }
}

/** สถานะเครื่องมือขีดเขียน: เครื่องมือที่เลือก + สีและขนาด (จำแยกตามเครื่องมือ) */
class MarkTools(default: MarkTool) {
    var tool by mutableStateOf(default)
    val colorOf = mutableStateMapOf(MarkTool.PEN to MarkColors[5], MarkTool.HIGHLIGHT to MarkColors[0], MarkTool.TEXT to MarkColors[4], MarkTool.NOTE to MarkColors[0])
    val sizeOf = mutableStateMapOf(MarkTool.PEN to 0.3f, MarkTool.HIGHLIGHT to 0.4f, MarkTool.ERASER to 0.4f, MarkTool.TEXT to 0.35f, MarkTool.NOTE to 0.3f)
}

@Composable
fun rememberMarkTools(default: MarkTool): MarkTools = remember { MarkTools(default) }

/** คำขอพิมพ์/แก้ข้อความหรือโน้ตแปะ (เกิดจากการแตะบนหน้า) */
data class MarkTextEdit(val existing: MarkText?, val page: Int, val x: Float, val y: Float, val sticky: Boolean)

/** ตำแหน่งของหน้าโน้ตในเนื้อหา (พิกเซล นับจากบนสุดของเนื้อหา) */
data class PageRect(val top: Float, val height: Float)

/** สองนิ้ว: เลื่อนหน้าขึ้นลงจนกว่าจะยกนิ้วทั้งหมด */
private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.panUntilUp(onPan: (Float) -> Unit) {
    while (true) {
        val ev = awaitPointerEvent()
        val on = ev.changes.filter { it.pressed }
        if (on.isEmpty()) break
        if (on.size > 1) onPan(on.map { it.position.y - it.previousPosition.y }.average().toFloat())
        ev.changes.forEach { it.consume() }
    }
}

/**
 * ชั้นวาดที่รับนิ้ว: วางทับหน้า/กระดาน (ขนาดเท่ากัน) แล้วเขียนตามเครื่องมือใน [tools]
 * ลากนิ้วเดียวเพื่อเขียน (สองนิ้ว = ยกเลิกเส้นที่กำลังลาก)
 *
 * [scrollY] ไม่ null = วาดบนหน้าโน้ตที่เลื่อนได้ (หลายหน้าต่อกันตาม [pageRects]): ชั้นนี้อยู่นิ่งทับจอ
 * พิกัด y คิดจากบนสุดของหน้านั้น หารด้วยความกว้าง และสองนิ้วเลื่อนหน้าผ่าน [onPan]
 */
@Composable
fun MarkSurface(
    history: MarkHistory,
    page: Int,
    tools: MarkTools,
    onTextRequest: (MarkTextEdit) -> Unit,
    modifier: Modifier = Modifier,
    scrollY: (() -> Float)? = null,
    pageRects: () -> List<PageRect> = { emptyList() },
    onPan: ((Float) -> Unit)? = null,
    mapColor: ((Int) -> Int)? = null
) {
    val flowing = scrollY != null
    val scrollNow by rememberUpdatedState(scrollY)
    val panNow by rememberUpdatedState(onPan)
    val rectsNow by rememberUpdatedState(pageRects)
    val vm = history
    val marks by vm.marks.collectAsState()
    var live by remember { mutableStateOf<MarkStroke?>(null) }
    var eraserAt by remember { mutableStateOf<Offset?>(null) }
    val curTool by rememberUpdatedState(tools.tool)
    val curColor by rememberUpdatedState(tools.colorOf[tools.tool] ?: MarkColors[0])
    val curSize by rememberUpdatedState(tools.sizeOf[tools.tool] ?: 0.4f)
    val curPage by rememberUpdatedState(page)
    val onText by rememberUpdatedState(onTextRequest)
                // หน้าโน้ต: เส้นเดิมอยู่คนละชั้นกับเส้นที่กำลังลาก จะได้ไม่ต้องวาดใหม่ทั้งหมดทุกครั้งที่นิ้วขยับ
                if (flowing) Canvas(Modifier.fillMaxSize().graphicsLayer { clip = true }) {
                    val sy = scrollNow?.invoke() ?: 0f
                    rectsNow().forEachIndexed { i, r ->
                        if (r.top + r.height < sy || r.top > sy + size.height) return@forEachIndexed
                        drawIntoCanvas {
                            it.save(); it.translate(0f, r.top - sy)
                            MarkPainter.draw(it.nativeCanvas, marks, i, size.width, size.width, null, mapColor)
                            it.restore()
                        }
                    }
                }
                Canvas(
                    modifier.fillMaxSize().graphicsLayer { clip = flowing }.pointerInput(flowing) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val W = size.width.toFloat().coerceAtLeast(1f)
                            val H = if (flowing) W else size.height.toFloat().coerceAtLeast(1f)
                            // หน้าโน้ต: เขียนลงหน้าที่นิ้วแตะ แตะนอกหน้า (แถบคั่น) ใช้เลื่อนสองนิ้วได้อย่างเดียว
                            val scroll0 = scrollNow?.invoke() ?: 0f
                            val rects = if (flowing) rectsNow() else emptyList()
                            val hitPage = rects.indexOfFirst { (down.position.y + scroll0) in it.top..(it.top + it.height) }
                            if (flowing && hitPage < 0) {
                                down.consume()
                                panNow?.let { panUntilUp(it) }
                                return@awaitEachGesture
                            }
                            val maxY = if (flowing) rects[hitPage].height / W else 1f
                            // ระหว่างลากนิ้วเดียวหน้าไม่เลื่อน ใช้ค่าตอนแตะได้ทั้งเส้น
                            val sy = if (flowing) scroll0 - rects[hitPage].top else 0f
                            val p0 = if (flowing) hitPage else curPage
                            fun nx(o: Offset) = (o.x / W).coerceIn(0f, 1f)
                            fun ny(o: Offset) = ((o.y + sy) / H).coerceIn(0f, maxY)
                            when (val t = curTool) {
                                MarkTool.PEN, MarkTool.HIGHLIGHT -> {
                                    val pts = arrayListOf(nx(down.position), ny(down.position))
                                    val width = markSize(t, curSize)
                                    val color = curColor
                                    live = MarkStroke(p0, t == MarkTool.HIGHLIGHT, color, width, pts.toList())
                                    down.consume()
                                    var cancelled = false
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        if (ev.changes.count { it.pressed } > 1) { cancelled = true; break }
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) break
                                        val x = nx(ch.position); val y = ny(ch.position)
                                        val lx = pts[pts.size - 2]; val ly = pts[pts.size - 1]
                                        if (hypot((x - lx) * W, (y - ly) * H) > 2.5f) {
                                            pts.add(x); pts.add(y)
                                            live = MarkStroke(p0, t == MarkTool.HIGHLIGHT, color, width, pts.toList())
                                        }
                                        ch.consume()
                                    }
                                    val s = live
                                    live = null
                                    if (cancelled) panNow?.let { panUntilUp(it) }
                                    if (!cancelled && s != null) vm.commit(vm.marks.value.copy(strokes = vm.marks.value.strokes + s))
                                }
                                MarkTool.ERASER -> {
                                    vm.beginChange()
                                    val r = markSize(t, curSize) * W
                                    fun eraseAt(at: Offset) {
                                        eraserAt = at
                                        val o = Offset(at.x, at.y + sy)
                                        val m = vm.marks.value
                                        val strokes = m.strokes.filterNot { s ->
                                            s.page == p0 && (0 until s.pts.size / 2).any { k ->
                                                hypot(s.pts[k * 2] * W - o.x, s.pts[k * 2 + 1] * H - o.y) <= r + s.width * W / 2
                                            }
                                        }
                                        val texts = m.texts.filterNot { tx ->
                                            tx.page == p0 && MarkPainter.bounds(tx, W, H).let { b ->
                                                o.x in (b.left - r)..(b.right + r) && o.y in (b.top - r)..(b.bottom + r)
                                            }
                                        }
                                        if (strokes.size != m.strokes.size || texts.size != m.texts.size) vm.setLive(PdfMarks(strokes, texts))
                                    }
                                    eraseAt(down.position)
                                    down.consume()
                                    var two = false
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        if (panNow != null && ev.changes.count { it.pressed } > 1) { two = true; break }
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) break
                                        eraseAt(ch.position)
                                        ch.consume()
                                    }
                                    eraserAt = null
                                    if (two) { vm.cancelChange(); panNow?.let { panUntilUp(it) } } else vm.endChange()
                                }
                                MarkTool.TEXT, MarkTool.NOTE -> {
                                    // แตะที่ว่าง = เพิ่มใหม่ · แตะกล่องเดิม = แก้ไข · ลากกล่องเดิม = ย้าย
                                    val hit = vm.marks.value.texts.lastOrNull { it.page == p0 && MarkPainter.bounds(it, W, H).contains(down.position.x, down.position.y + sy) }
                                    var moved = false
                                    val start = down.position
                                    if (hit != null) vm.beginChange()
                                    down.consume()
                                    var two = false
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        if (panNow != null && ev.changes.count { it.pressed } > 1) { two = true; break }
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) break
                                        val d = ch.position - start
                                        if (!moved && d.getDistance() > viewConfiguration.touchSlop) moved = true
                                        if (moved && hit != null) {
                                            val nxp = (hit.x + d.x / W).coerceIn(0f, 0.95f)
                                            val nyp = (hit.y + d.y / H).coerceIn(0f, if (flowing) (maxY - 0.04f).coerceAtLeast(0f) else 0.97f)
                                            val m = vm.marks.value
                                            vm.setLive(m.copy(texts = m.texts.map { if (it.id == hit.id) it.copy(x = nxp, y = nyp) else it }))
                                        }
                                        ch.consume()
                                    }
                                    if (two) { vm.cancelChange(); panNow?.let { panUntilUp(it) } }
                                    else if (hit != null) vm.endChange()
                                    if (!moved && !two) {
                                        onText(if (hit != null) MarkTextEdit(hit, p0, hit.x, hit.y, hit.sticky)
                                        else MarkTextEdit(null, p0, nx(start).coerceAtMost(0.9f), ny(start).coerceAtMost(if (flowing) (maxY - 0.05f).coerceAtLeast(0f) else 0.95f), t == MarkTool.NOTE))
                                    }
                                }
                            }
                        }
                    }
                ) {
                    if (flowing) live?.let { l ->
                        val sy = (scrollNow?.invoke() ?: 0f) - (rectsNow().getOrNull(l.page)?.top ?: 0f)
                        drawIntoCanvas {
                            it.save(); it.translate(0f, -sy)
                            MarkPainter.draw(it.nativeCanvas, PdfMarks(), l.page, size.width, size.width, l, mapColor)
                            it.restore()
                        }
                    }
                    else drawIntoCanvas { MarkPainter.draw(it.nativeCanvas, marks, page, size.width, size.height, live) }
                    eraserAt?.let { o ->
                        val r = markSize(MarkTool.ERASER, tools.sizeOf[MarkTool.ERASER] ?: 0.4f) * size.width
                        drawCircle(Color(0x33000000), r, o)
                        drawCircle(if (flowing) Color(0xFF8A9A95) else Color(0xFF18302C), r, o, style = Stroke(2f))
                    }
                }
}

/** แผงเครื่องมือ: ปากกา ไฮไลต์ ยางลบ ข้อความ โน้ต + สี + ขนาด */
@Composable
fun MarkToolPanel(tools: MarkTools, multiPage: Boolean, modifier: Modifier = Modifier, twoFingerScroll: Boolean = false, mapColor: ((Int) -> Int)? = null) {
    val c = AppTheme.colors
    Column(modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MarkTool.values().forEach { t ->
                    ToolButton(
                        icon = when (t) {
                            MarkTool.PEN -> Icons.Filled.Edit
                            MarkTool.HIGHLIGHT -> Icons.Filled.BorderColor
                            MarkTool.ERASER -> Icons.Filled.CleaningServices
                            MarkTool.TEXT -> Icons.Filled.TextFields
                            MarkTool.NOTE -> Icons.Filled.StickyNote2
                        },
                        label = t.label, selected = tools.tool == t
                    ) { tools.tool = t }
                }
            }
            if (tools.tool != MarkTool.ERASER) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                    MarkColors.forEach { col ->
                        val sel = tools.colorOf[tools.tool] == col
                        Box(
                            Modifier.size(30.dp).clip(CircleShape)
                                .then(if (sel) Modifier.border(2.5.dp, c.ink, CircleShape) else Modifier.border(1.dp, c.line, CircleShape))
                                .padding(if (sel) 4.dp else 2.dp).clip(CircleShape).background(Color(if (tools.tool == MarkTool.NOTE) col else mapColor?.invoke(col) ?: col))
                                .clickable { tools.colorOf[tools.tool] = col }
                                .semantics { contentDescription = "สี" }
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (tools.tool == MarkTool.TEXT || tools.tool == MarkTool.NOTE) "ขนาด" else "หนา", style = MaterialTheme.typography.labelMedium, color = c.muted)
                Slider(
                    value = tools.sizeOf[tools.tool] ?: 0.4f, onValueChange = { tools.sizeOf[tools.tool] = it },
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp).height(32.dp)
                )
                // ตัวอย่างความหนา
                Box(Modifier.width(44.dp).height(24.dp), contentAlignment = Alignment.Center) {
                    val col = (tools.colorOf[tools.tool] ?: MarkColors[5]).let { Color(if (tools.tool == MarkTool.NOTE) it else mapColor?.invoke(it) ?: it) }
                    val frac = markSize(tools.tool, tools.sizeOf[tools.tool] ?: 0.4f)
                    val dp = (frac * 360).coerceIn(2f, 22f).dp
                    when (tools.tool) {
                        MarkTool.TEXT, MarkTool.NOTE -> Text("ก", color = col, fontWeight = FontWeight.SemiBold, fontSize = (frac * 360).coerceIn(10f, 26f).sp)
                        MarkTool.ERASER -> Box(Modifier.size(dp).clip(CircleShape).border(1.5.dp, c.ink, CircleShape))
                        else -> Box(Modifier.fillMaxWidth().height(dp).clip(RoundedCornerShape(dp / 2)).background(if (tools.tool == MarkTool.HIGHLIGHT) col.copy(alpha = 0.45f) else col))
                    }
                }
            }
            Text(
                when (tools.tool) {
                    MarkTool.PEN, MarkTool.HIGHLIGHT -> if (multiPage) "ลากนิ้วเดียวเพื่อเขียน · ปุ่ม < > เปลี่ยนหน้า" else if (twoFingerScroll) "นิ้วเดียว = วาด · สองนิ้ว = เลื่อนหน้า" else "ลากนิ้วเดียวเพื่อเขียนหรือวาด"
                    MarkTool.ERASER -> "ลากผ่านเส้นหรือข้อความเพื่อลบ · ลบพลาดกดย้อนกลับได้"
                    MarkTool.TEXT -> "แตะบนหน้าเพื่อพิมพ์ · แตะข้อความเดิมเพื่อแก้ · ลากเพื่อย้าย"
                    MarkTool.NOTE -> "แตะบนหน้าเพื่อแปะโน้ต · แตะโน้ตเดิมเพื่อแก้ · ลากเพื่อย้าย"
                },
                style = MaterialTheme.typography.labelSmall, color = c.muted
            )
    }
}

/** หน้าต่างพิมพ์/แก้/ลบ ข้อความหรือโน้ตแปะ */
@Composable
fun MarkTextDialog(history: MarkHistory, tools: MarkTools, e: MarkTextEdit, onClose: () -> Unit) {
    val c = AppTheme.colors
    val vm = history
        var text by remember(e) { mutableStateOf(e.existing?.text ?: "") }
        AlertDialog(
            onDismissRequest = { onClose() },
            containerColor = c.surface,
            title = { Text(if (e.sticky) (if (e.existing == null) "แปะโน้ต" else "แก้โน้ต") else (if (e.existing == null) "เพิ่มข้อความ" else "แก้ข้อความ")) },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(1000) },
                    minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(if (e.sticky) "เช่น ถามอาจารย์เรื่องนี้" else "เช่น สำคัญ! ออกสอบ") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val m = vm.marks.value
                    val t = text.trim()
                    when {
                        e.existing != null && t.isEmpty() -> vm.commit(m.copy(texts = m.texts.filterNot { it.id == e.existing.id }))
                        e.existing != null -> vm.commit(m.copy(texts = m.texts.map { if (it.id == e.existing.id) it.copy(text = t) else it }))
                        t.isNotEmpty() -> {
                            val tl = if (e.sticky) MarkTool.NOTE else MarkTool.TEXT
                            vm.commit(m.copy(texts = m.texts + MarkText(
                                id = System.nanoTime(), page = e.page, x = e.x, y = e.y, text = t,
                                color = tools.colorOf[tl] ?: MarkColors[4], size = markSize(tl, tools.sizeOf[tl] ?: 0.35f), sticky = e.sticky
                            )))
                        }
                    }
                    onClose()
                }) { Text("บันทึก") }
            },
            dismissButton = {
                Row {
                    if (e.existing != null) TextButton(onClick = {
                        val m = vm.marks.value
                        vm.commit(m.copy(texts = m.texts.filterNot { it.id == e.existing.id }))
                        onClose()
                    }) { Text("ลบ", color = c.now) }
                    TextButton(onClick = { onClose() }) { Text("ยกเลิก") }
                }
            }
        )
}

/** หน้าขีดเขียนเต็มจอ (PDF): แถบบน + หน้า + แผงเครื่องมือ */
@Composable
fun MarkEditor(
    history: MarkHistory,
    pages: Int,
    startPage: Int,
    ratioOf: (Int) -> Float,
    defaultTool: MarkTool,
    onDone: (page: Int) -> Unit,
    extraTop: @Composable RowScope.() -> Unit = {},
    pageContent: @Composable BoxScope.(page: Int, widthPx: Int) -> Unit
) {
    val c = AppTheme.colors
    val vm = history
    val canUndo by vm.canUndo.collectAsState()
    val canRedo by vm.canRedo.collectAsState()
    var page by remember { mutableIntStateOf(startPage.coerceIn(0, (pages - 1).coerceAtLeast(0))) }
    val tools = rememberMarkTools(defaultTool)
    var textEdit by remember { mutableStateOf<MarkTextEdit?>(null) }

    BackHandler { onDone(page) }

    Column(Modifier.fillMaxSize().background(Color(0xFF2B3330))) {
        // แถบบน: ย้อนกลับ ทำซ้ำ หน้า เสร็จ
        Row(
            Modifier.fillMaxWidth().background(c.surface).statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = vm::undo, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "ย้อนกลับ") }
            IconButton(onClick = vm::redo, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "ทำซ้ำ") }
            Spacer(Modifier.weight(1f))
            if (pages > 1) {
                IconButton(onClick = { if (page > 0) page-- }, enabled = page > 0) { Icon(Icons.Filled.ChevronLeft, contentDescription = "หน้าก่อน") }
                Text("หน้า ${page + 1} / $pages", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { if (page < pages - 1) page++ }, enabled = page < pages - 1) { Icon(Icons.Filled.ChevronRight, contentDescription = "หน้าถัดไป") }
                Spacer(Modifier.weight(1f))
            }
            extraTop()
            Button(
                onClick = { onDone(page) },
                colors = ButtonDefaults.buttonColors(containerColor = c.ink, contentColor = c.surface),
                contentPadding = PaddingValues(horizontal = 14.dp)
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("เสร็จ")
            }
        }

        // หน้า + ชั้นวาด
        Box(Modifier.weight(1f).fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
            val ratio = ratioOf(page)
            var widthPx by remember { mutableIntStateOf(0) }
            Box(
                Modifier.aspectRatio(1f / ratio.coerceAtLeast(0.05f), matchHeightConstraintsFirst = true)
                    .onSizeChanged { widthPx = it.width }
            ) {
                pageContent(page, widthPx)
                MarkSurface(vm, page, tools, onTextRequest = { textEdit = it })
            }
        }
        MarkToolPanel(tools, multiPage = pages > 1, modifier = Modifier.background(c.surface).navigationBarsPadding())
    }

    textEdit?.let { e -> MarkTextDialog(vm, tools, e) { textEdit = null } }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val c = AppTheme.colors
    Column(
        Modifier.width(62.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 2.dp)
            .semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(width = 48.dp, height = 38.dp).clip(RoundedCornerShape(14.dp)).background(if (selected) c.ink else Color.Transparent),
            contentAlignment = Alignment.Center
        ) { Icon(icon, contentDescription = null, tint = if (selected) c.surface else c.ink, modifier = Modifier.size(21.dp)) }
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (selected) c.ink else c.muted, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}
