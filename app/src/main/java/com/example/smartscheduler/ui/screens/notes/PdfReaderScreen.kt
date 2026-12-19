package com.example.smartscheduler.ui.screens.notes

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.smartscheduler.data.local.entity.NoteEntity
import com.example.smartscheduler.data.repository.NoteRepository
import com.example.smartscheduler.ui.theme.AppTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.sqrt

/** โหมดอ่าน: ปกติ / ถนอมสายตา (โทนอุ่น) / กลางคืน (กลับสี พื้นดำ ตัวหนังสือสว่าง) */
enum class ReadingTheme(val label: String) { NORMAL("ปกติ"), SEPIA("ถนอมสายตา"), NIGHT("กลางคืน") }

/** ทิศการอ่าน: เลื่อนขึ้นลง / พลิกซ้ายขวาทีละหน้า */
enum class ReadDirection(val label: String) { VERTICAL("เลื่อนขึ้นลง"), HORIZONTAL("พลิกซ้ายขวา (ทีละหน้า)") }

@HiltViewModel
class PdfReaderViewModel @Inject constructor(
    private val repo: NoteRepository,
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle
) : ViewModel() {
    private val id = savedState.get<Long>("id") ?: -1L
    private val prefs = context.getSharedPreferences("pdf_reader", Context.MODE_PRIVATE)

    private val _note = MutableStateFlow<NoteEntity?>(null)
    val note: StateFlow<NoteEntity?> = _note.asStateFlow()
    /** สัดส่วน สูง/กว้าง ของแต่ละหน้า (null = ยังเปิดไม่เสร็จ / เปิดไม่ได้) */
    private val _ratios = MutableStateFlow<List<Float>?>(null)
    val ratios: StateFlow<List<Float>?> = _ratios.asStateFlow()
    private val _error = MutableStateFlow(false)
    val error: StateFlow<Boolean> = _error.asStateFlow()
    private val _theme = MutableStateFlow(runCatching { ReadingTheme.valueOf(prefs.getString("theme", null) ?: "") }.getOrDefault(ReadingTheme.NORMAL))
    val theme: StateFlow<ReadingTheme> = _theme.asStateFlow()
    private val _direction = MutableStateFlow(runCatching { ReadDirection.valueOf(prefs.getString("direction", null) ?: "") }.getOrDefault(ReadDirection.VERTICAL))
    val direction: StateFlow<ReadDirection> = _direction.asStateFlow()
    fun setDirection(d: ReadDirection) { _direction.value = d; prefs.edit().putString("direction", d.name).apply() }

    // ---------- รอยขีดเขียน (เก็บแยกไว้ที่ notes/<id>/marks.json ไม่แก้ไฟล์ต้นฉบับ และติดไปกับไฟล์สำรอง) ----------
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val marksFile get() = java.io.File(repo.noteDir(id), "marks.json")
    private val _marks = MutableStateFlow(PdfMarks())
    val marks: StateFlow<PdfMarks> = _marks.asStateFlow()
    private val undoStack = ArrayDeque<PdfMarks>()
    private val redoStack = ArrayDeque<PdfMarks>()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()
    private var pending: PdfMarks? = null

    private fun stacksChanged() { _canUndo.value = undoStack.isNotEmpty(); _canRedo.value = redoStack.isNotEmpty() }
    private fun push(old: PdfMarks) {
        undoStack.addLast(old); if (undoStack.size > 200) undoStack.removeFirst()
        redoStack.clear(); stacksChanged()
    }
    /** เปลี่ยนแล้วจบในครั้งเดียว (เส้นใหม่ ข้อความใหม่) */
    fun commit(m: PdfMarks) { if (m == _marks.value) return; push(_marks.value); _marks.value = m; scheduleSave() }
    /** เปลี่ยนต่อเนื่อง (ลบ/ลากย้าย): เริ่ม → อัปเดตหลายครั้ง → จบ = ย้อนกลับได้ทีเดียว */
    fun beginChange() { pending = _marks.value }
    fun setLive(m: PdfMarks) { _marks.value = m }
    fun endChange() {
        val old = pending ?: return
        pending = null
        if (old != _marks.value) { push(old); scheduleSave() }
    }
    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(_marks.value); _marks.value = prev; stacksChanged(); scheduleSave()
    }
    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(_marks.value); _marks.value = next; stacksChanged(); scheduleSave()
    }
    private var marksJob: Job? = null
    private fun scheduleSave() {
        marksJob?.cancel()
        marksJob = viewModelScope.launch(Dispatchers.IO) { delay(400); saveMarksNow() }
    }
    private fun saveMarksNow() {
        runCatching {
            val m = _marks.value
            val f = marksFile
            if (m.isEmpty()) { f.delete(); return }
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.parentFile, "marks.json.tmp")
            tmp.writeText(json.encodeToString(PdfMarks.serializer(), m))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    // ---------- ส่งออก ----------
    /** ความคืบหน้าการสร้างไฟล์ (null = ไม่ได้ทำอยู่) */
    private val _exporting = MutableStateFlow<Float?>(null)
    val exporting: StateFlow<Float?> = _exporting.asStateFlow()

    fun exportName(withMarks: Boolean): String {
        val base = (_note.value?.title ?: "เอกสาร").removeSuffix(".pdf").removeSuffix(".PDF")
            .replace(Regex("[^\\p{L}\\p{M}\\p{N} ._-]"), " ").trim().ifEmpty { "เอกสาร" }.take(80)
        return if (withMarks) "$base-ขีดเขียน.pdf" else "$base.pdf"
    }

    /** เขียนไฟล์ PDF: ต้นฉบับ = คัดลอก, พร้อมรอย = วาดแต่ละหน้าเป็นภาพแล้ววาดรอยทับ */
    private suspend fun writePdf(out: java.io.OutputStream, withMarks: Boolean) {
        val path = _note.value?.filePath ?: error("no file")
        if (!withMarks || _marks.value.isEmpty()) {
            repo.fileOf(path).inputStream().use { it.copyTo(out) }
            return
        }
        val marks = _marks.value
        val doc = android.graphics.pdf.PdfDocument()
        try {
            val count = lock.withLock { renderer?.pageCount ?: 0 }
            for (i in 0 until count) {
                currentCoroutineContext().ensureActive()
                lock.withLock {
                    val r = renderer ?: error("closed")
                    r.openPage(i).use { pg ->
                        val pw = pg.width.coerceAtLeast(1); val ph = pg.height.coerceAtLeast(1)
                        // ความละเอียด ~2 เท่าของ 72 dpi (ไม่เกิน 1700 พิกเซล) พอสำหรับอ่าน/พิมพ์ ไฟล์ไม่ใหญ่เกิน
                        val scale = minOf(2f, 1700f / pw)
                        val bw = (pw * scale).toInt().coerceAtLeast(1); val bh = (ph * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(AColor.WHITE)
                        pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val cv = android.graphics.Canvas(bmp)
                        MarkPainter.draw(cv, marks, i, bw.toFloat(), bh.toFloat())
                        val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(pw, ph, i + 1).create())
                        page.canvas.drawBitmap(bmp, null, android.graphics.Rect(0, 0, pw, ph), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                        doc.finishPage(page)
                        bmp.recycle()
                    }
                }
                _exporting.value = (i + 1f) / count
            }
            doc.writeTo(out)
        } finally { doc.close() }
    }

    /** บันทึกลงไฟล์ที่ผู้ใช้เลือก */
    fun exportTo(uri: android.net.Uri, withMarks: Boolean, done: (Boolean) -> Unit) {
        viewModelScope.launch {
            _exporting.value = 0f
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "w")!!.use { writePdf(it, withMarks) } }.isSuccess
            }
            _exporting.value = null
            done(ok)
        }
    }

    /** สร้างไฟล์ชั่วคราวไว้แชร์ (cache/exports) */
    fun exportForShare(withMarks: Boolean, done: (android.net.Uri?) -> Unit) {
        viewModelScope.launch {
            _exporting.value = 0f
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(context.cacheDir, "exports").apply { deleteRecursively(); mkdirs() }
                    val f = java.io.File(dir, exportName(withMarks))
                    f.outputStream().use { writePdf(it, withMarks) }
                    androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                }.getOrNull()
            }
            _exporting.value = null
            done(uri)
        }
    }

    private var fd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val lock = Mutex()
    // แคชรูปหน้า (จำกัดตามหน่วยความจำ)
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val n = repo.getNote(id)
            _note.value = n
            runCatching {
                val f = marksFile
                if (f.exists()) _marks.value = json.decodeFromString(PdfMarks.serializer(), f.readText())
            }
            val path = n?.filePath
            if (path == null) { _error.value = true; return@launch }
            runCatching {
                lock.withLock {
                    val f = ParcelFileDescriptor.open(repo.fileOf(path), ParcelFileDescriptor.MODE_READ_ONLY)
                    val r = PdfRenderer(f)
                    fd = f; renderer = r
                    _ratios.value = (0 until r.pageCount).map { i -> r.openPage(i).use { it.height.toFloat() / it.width.coerceAtLeast(1) } }
                }
            }.onFailure { _error.value = true }
        }
    }

    fun setTheme(t: ReadingTheme) { _theme.value = t; prefs.edit().putString("theme", t.name).apply() }

    /** วาดหน้า [index] กว้าง [width] พิกเซล (จำกัดไม่เกิน ~8 ล้านพิกเซล) */
    suspend fun render(index: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        val ratio = _ratios.value?.getOrNull(index) ?: return@withContext null
        var w = width.coerceIn(60, 4096)
        if (w * w * ratio > 8_000_000f) w = sqrt(8_000_000f / ratio).toInt()
        val key = "$index@$w"
        cache.get(key)?.let { return@withContext it }
        lock.withLock {
            val r = renderer ?: return@withLock null
            runCatching {
                r.openPage(index).use { page ->
                    val h = (w * ratio).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(AColor.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    cache.put(key, bmp)
                    bmp
                }
            }.getOrNull()
        }
    }

    private var saveJob: Job? = null
    fun pageChanged(page: Int) {
        val n = _note.value ?: return
        if (n.lastPage == page) return
        _note.value = n.copy(lastPage = page)
        saveJob?.cancel()
        saveJob = viewModelScope.launch { delay(600); repo.setLastPage(n.noteId, page) }
    }

    @OptIn(DelicateCoroutinesApi::class)
    override fun onCleared() {
        val n = _note.value
        if (n != null) GlobalScope.launch(NonCancellable) { repo.setLastPage(n.noteId, n.lastPage) }
        if (marksJob?.isActive == true) { marksJob?.cancel(); saveMarksNow() }
        runCatching { renderer?.close() }
        runCatching { fd?.close() }
        cache.evictAll()
    }
}

private fun themeFilter(t: ReadingTheme): ColorFilter? = when (t) {
    ReadingTheme.NORMAL -> null
    // โทนอุ่น: ลดฟ้า เพิ่มเหลือง (พื้นขาวกลายเป็นครีม)
    ReadingTheme.SEPIA -> ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
        0.98f, 0f, 0f, 0f, 0f,
        0f, 0.93f, 0f, 0f, 0f,
        0f, 0f, 0.80f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f
    )))
    // กลับสี: พื้นเทาเข้ม ตัวหนังสือเทาอ่อน (ไม่ขาวจ้า)
    ReadingTheme.NIGHT -> ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
        -0.85f, 0f, 0f, 0f, 235f,
        0f, -0.85f, 0f, 0f, 235f,
        0f, 0f, -0.85f, 0f, 230f,
        0f, 0f, 0f, 1f, 0f
    )))
}

private fun themeBackground(t: ReadingTheme) = when (t) {
    ReadingTheme.NORMAL -> Color(0xFF2B3330)
    ReadingTheme.SEPIA -> Color(0xFF3A3328)
    ReadingTheme.NIGHT -> Color(0xFF0B0E0D)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PdfReaderScreen(onBack: () -> Unit, viewModel: PdfReaderViewModel = hiltViewModel()) {
    val c = AppTheme.colors
    val note by viewModel.note.collectAsState()
    val ratios by viewModel.ratios.collectAsState()
    val error by viewModel.error.collectAsState()
    val theme by viewModel.theme.collectAsState()
    val direction by viewModel.direction.collectAsState()
    val marks by viewModel.marks.collectAsState()
    val exporting by viewModel.exporting.collectAsState()
    val markedPages = remember(marks) { marks.pages() }
    var editPage by remember { mutableStateOf<Int?>(null) }
    var exportSheet by remember { mutableStateOf(false) }
    var saveWithMarks by remember { mutableStateOf(true) }
    val ctx = LocalContext.current
    val saveLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) viewModel.exportTo(uri, saveWithMarks) { ok ->
            android.widget.Toast.makeText(ctx, if (ok) "บันทึกไฟล์แล้ว" else "บันทึกไม่สำเร็จ", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val horizontal = direction == ReadDirection.HORIZONTAL
    val list = rememberLazyListState()
    val thumbs = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var bars by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var goTo by remember { mutableStateOf(false) }
    var resume by remember { mutableStateOf<Int?>(null) }
    // ซูม: โหมดเลื่อน = ซูมทั้งรายการ (ลากเกินขอบบน/ล่างส่งต่อให้รายการเลื่อน), โหมดพลิก = ซูมทีละหน้า
    val listZoom = remember { PdfZoomState { dy -> list.dispatchRawDelta(dy) } }
    val pageZooms = remember { HashMap<Int, PdfZoomState>() }
    fun pageZoom(i: Int) = pageZooms.getOrPut(i) { PdfZoomState() }
    var boxWidth by remember { mutableIntStateOf(0) }
    val pages = ratios?.size ?: 0
    val pager = androidx.compose.foundation.pager.rememberPagerState { pages }
    fun jump(i: Int, animate: Boolean = false) {
        if (pages == 0) return
        val p = i.coerceIn(0, pages - 1)
        scope.launch {
            if (horizontal) { if (animate) pager.animateScrollToPage(p) else pager.scrollToPage(p) }
            else list.scrollToItem(p)
        }
    }

    BackHandler { onBack() }

    // อ่านอยู่: จอไม่ดับเอง / ซ่อนแถบด้านบนของระบบเมื่อซ่อนแถบเครื่องมือ
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            (view.context as? Activity)?.window?.let { w ->
                WindowCompat.getInsetsController(w, view).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    LaunchedEffect(bars) {
        (view.context as? Activity)?.window?.let { w ->
            val ctl = WindowCompat.getInsetsController(w, view)
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (bars) ctl.show(WindowInsetsCompat.Type.systemBars()) else ctl.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    // เปิดมา: กลับไปหน้าที่อ่านค้าง
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(pages, note?.noteId) {
        val n = note ?: return@LaunchedEffect
        if (!restored && pages > 0) {
            restored = true
            val last = n.lastPage.coerceIn(0, pages - 1)
            if (last > 0) { jump(last); resume = last; delay(4500); resume = null }
        }
    }

    // หน้าปัจจุบัน = หน้าที่กินพื้นที่จอมากสุด (โหมดพลิก = หน้าที่แสดงอยู่)
    val listCurrent by remember {
        derivedStateOf {
            val info = list.layoutInfo
            info.visibleItemsInfo.maxByOrNull { item ->
                val top = maxOf(item.offset, info.viewportStartOffset)
                val bottom = minOf(item.offset + item.size, info.viewportEndOffset)
                bottom - top
            }?.index ?: list.firstVisibleItemIndex
        }
    }
    val current = if (horizontal) pager.currentPage else listCurrent
    LaunchedEffect(current, restored) { if (restored) viewModel.pageChanged(current) }
    // เปลี่ยนทิศการอ่าน: อยู่หน้าเดิม
    LaunchedEffect(direction) { if (restored) note?.let { jump(it.lastPage) } }
    LaunchedEffect(current) { if (pages > 0) runCatching { thumbs.animateScrollToItem((current - 3).coerceAtLeast(0)) } }

    val filter = remember(theme) { themeFilter(theme) }
    val activeZoom = if (horizontal) pageZoom(current) else listZoom
    val currentNow by rememberUpdatedState(current)
    val scale = activeZoom.scale
    LaunchedEffect(direction) { listZoom.reset(); pageZooms.values.forEach { it.reset() } }
    // ซูมแล้ววาดใหม่ให้คมขึ้น (แบ่งเป็นขั้น วาดใหม่ตอนหยุดซูม ไม่วาดระหว่างขยับนิ้ว)
    fun quality(s: Float) = when { s > 2.4f -> 3f; s > 1.4f -> 2f; else -> 1f }

    Box(Modifier.fillMaxSize().background(themeBackground(theme))) {
        when {
            error -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.BrokenImage, contentDescription = null, tint = c.muted, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(12.dp))
                Text("เปิดไฟล์นี้ไม่ได้", color = c.ink, style = MaterialTheme.typography.titleMedium)
                Text("ไฟล์อาจเสียหรือมีรหัสผ่าน", color = c.muted, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onBack) { Text("กลับ") }
            }
            ratios == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = c.ink)
            else -> Box(
                Modifier
                    .fillMaxSize()
                    .onSizeChanged { boxWidth = it.width }
                    .pointerInput(horizontal) {
                        detectTapGestures(
                            onTap = { bars = !bars },
                            onDoubleTap = { p -> (if (horizontal) pageZoom(currentNow) else listZoom).toggleAt(p, scope) }
                        )
                    }
                    // โหมดเลื่อน: ซูมทั้งรายการ (ดักก่อนรายการด้วย Initial กันรายการเลื่อนตอนบีบนิ้ว)
                    .then(if (!horizontal) Modifier.pdfZoomGestures(listZoom, scope, passEdges = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial).pdfZoomLayer(listZoom) else Modifier)
            ) {
                if (horizontal) {
                    androidx.compose.foundation.pager.HorizontalPager(
                        state = pager,
                        modifier = Modifier.fillMaxSize(),
                        beyondBoundsPageCount = 1
                    ) { i ->
                        val ratio = ratios!![i]
                        val z = pageZoom(i)
                        // พลิกไปหน้าอื่นแล้ว หน้านี้กลับขนาดปกติ
                        LaunchedEffect(pager.settledPage) { if (pager.settledPage != i) z.reset() }
                        Box(
                            Modifier.fillMaxSize()
                                .pdfZoomGestures(z, scope, passEdges = true, pass = androidx.compose.ui.input.pointer.PointerEventPass.Main)
                                .pdfZoomLayer(z)
                        ) {
                            Box(Modifier.fillMaxSize().padding(top = 72.dp, bottom = 120.dp, start = 10.dp, end = 10.dp), contentAlignment = Alignment.Center) {
                                Box(Modifier.aspectRatio(1f / ratio.coerceAtLeast(0.05f), matchHeightConstraintsFirst = true)) {
                                    PageImage(viewModel, i, ratio, (boxWidth * quality(z.settled)).toInt(), filter, marks = marks)
                                }
                            }
                        }
                    }
                } else LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = !listZoom.zoomed,
                    contentPadding = PaddingValues(top = 72.dp, bottom = 120.dp, start = 8.dp, end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(ratios!!) { i, ratio ->
                        PageImage(viewModel, i, ratio, (boxWidth * quality(listZoom.settled)).toInt(), filter, marks = marks)
                    }
                }
            }
        }

        // โหมดพลิก: ลูกศรขอบจอ
        if (horizontal && bars && pages > 0 && scale <= 1.01f) {
            if (current > 0) EdgeArrow(Icons.Filled.ChevronLeft, "หน้าก่อน", Modifier.align(Alignment.CenterStart)) { jump(current - 1, animate = true) }
            if (current < pages - 1) EdgeArrow(Icons.Filled.ChevronRight, "หน้าถัดไป", Modifier.align(Alignment.CenterEnd)) { jump(current + 1, animate = true) }
        }

        // ป้ายซูม
        AnimatedVisibility(visible = scale > 1.01f, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter).padding(top = if (bars) 76.dp else 24.dp)) {
            Pill("${(scale * 100).toInt()}% · แตะ 2 ครั้งเพื่อกลับขนาดปกติ")
        }

        // แถบบน
        AnimatedVisibility(visible = bars, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(
                Modifier.fillMaxWidth().background(c.ground.copy(alpha = 0.94f)).statusBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "กลับ") }
                Text(note?.title ?: "", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (pages > 0) Text(
                    "${current + 1} / $pages", style = MaterialTheme.typography.labelLarge, color = c.muted,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { goTo = true }.padding(horizontal = 8.dp, vertical = 6.dp)
                )
                IconButton(onClick = { bars = true; editPage = current }) { Icon(Icons.Filled.Draw, contentDescription = "ขีดเขียน") }
                IconButton(onClick = { exportSheet = true }) { Icon(Icons.Filled.Download, contentDescription = "ดาวน์โหลด / แชร์") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "โหมดอ่านและทิศการอ่าน") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        ReadingTheme.values().forEach { t ->
                            DropdownMenuItem(
                                text = { Text(t.label) },
                                leadingIcon = { if (theme == t) Icon(Icons.Filled.Check, null) else Spacer(Modifier.size(24.dp)) },
                                onClick = { viewModel.setTheme(t); menu = false }
                            )
                        }
                        HorizontalDivider()
                        ReadDirection.values().forEach { d ->
                            DropdownMenuItem(
                                text = { Text(d.label) },
                                leadingIcon = { Icon(if (d == ReadDirection.HORIZONTAL) Icons.Filled.SwapHoriz else Icons.Filled.SwapVert, null) },
                                trailingIcon = { if (direction == d) Icon(Icons.Filled.Check, null) },
                                onClick = { viewModel.setDirection(d); menu = false }
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("ไปหน้า…") }, leadingIcon = { Icon(Icons.Filled.FormatListNumbered, null) }, onClick = { menu = false; goTo = true })
                    }
                }
            }
        }

        // อ่านต่อจากหน้าเดิม
        AnimatedVisibility(visible = resume != null && bars, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter).padding(top = 84.dp, start = 16.dp, end = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface).padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.History, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("อ่านต่อจากหน้า ${(resume ?: 0) + 1}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { resume = null; jump(0) }) { Text("เริ่มหน้าแรก") }
            }
        }

        // แถบล่าง: หน้าเล็ก + แถบเลื่อนหน้า
        AnimatedVisibility(visible = bars && pages > 0, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.fillMaxWidth().background(c.ground.copy(alpha = 0.96f)).navigationBarsPadding().padding(top = 10.dp, bottom = 6.dp)) {
                LazyRow(state = thumbs, contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(ratios.orEmpty()) { i, ratio ->
                        val selected = i == current
                        Box(
                            Modifier
                                .width(34.dp)
                                .height((34 * ratio).coerceIn(30f, 60f).dp)
                                .clip(RoundedCornerShape(3.dp))
                                .then(if (selected) Modifier.border(2.dp, c.now, RoundedCornerShape(3.dp)) else Modifier)
                                .clickable { jump(i) }
                                .semantics { contentDescription = "ไปหน้า ${i + 1}" }
                        ) {
                            PageImage(viewModel, i, ratio, 110, filter, thumb = true)
                            // หน้าที่มีรอยขีดเขียน
                            if (i in markedPages) Box(
                                Modifier.align(Alignment.TopEnd).padding(2.dp).size(9.dp).clip(androidx.compose.foundation.shape.CircleShape)
                                    .background(Color(0xFFE0A52A)).border(1.5.dp, Color.White, androidx.compose.foundation.shape.CircleShape)
                            )
                        }
                    }
                }
                var drag by remember { mutableStateOf<Float?>(null) }
                Slider(
                    value = drag ?: current.toFloat(),
                    onValueChange = { drag = it; jump(it.toInt()) },
                    onValueChangeFinished = { drag = null },
                    valueRange = 0f..(pages - 1).coerceAtLeast(1).toFloat(),
                    modifier = Modifier.padding(horizontal = 12.dp).height(32.dp)
                )
                Text(
                    if (horizontal) "ปัดหรือแตะลูกศรเพื่อพลิก · บีบนิ้วซูม · แตะกลางจอซ่อนแถบ" else "แตะกลางจอซ่อน/แสดงแถบ · บีบนิ้วซูม · แตะหน้าเล็กเพื่อกระโดด",
                    style = MaterialTheme.typography.labelSmall, color = c.muted, modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }

        // โหมดขีดเขียน (เต็มจอ ทับหน้าอ่าน)
        editPage?.let { start ->
            // pointerInput ว่าง = กันการแตะทะลุลงไปหน้าอ่านด้านล่าง
            Box(Modifier.fillMaxSize().pointerInput(Unit) {}) {
                PdfMarkupEditor(viewModel, start, filter) { p ->
                    editPage = null
                    jump(p)
                }
            }
        }
    }

    if (exportSheet) {
        ExportSheet(
            hasMarks = !marks.isEmpty(),
            pages = pages,
            onDismiss = { exportSheet = false },
            onSave = { withMarks ->
                exportSheet = false
                saveWithMarks = withMarks
                saveLauncher.launch(viewModel.exportName(withMarks))
            },
            onShare = { withMarks ->
                exportSheet = false
                viewModel.exportForShare(withMarks) { uri ->
                    if (uri == null) android.widget.Toast.makeText(ctx, "สร้างไฟล์ไม่สำเร็จ", android.widget.Toast.LENGTH_SHORT).show()
                    else {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                            .setType("application/pdf")
                            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        runCatching { ctx.startActivity(android.content.Intent.createChooser(send, "แชร์ไฟล์ PDF")) }
                    }
                }
            }
        )
    }

    exporting?.let { prog ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = c.surface,
            title = { Text("กำลังสร้างไฟล์ PDF") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth(), color = c.ink)
                    Spacer(Modifier.height(8.dp))
                    Text("${(prog * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = c.muted)
                }
            },
            confirmButton = {}
        )
    }

    if (goTo && pages > 0) {
        var text by remember { mutableStateOf("${current + 1}") }
        AlertDialog(
            onDismissRequest = { goTo = false },
            containerColor = c.surface,
            title = { Text("ไปหน้า") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it.filter(Char::isDigit).take(5) }, singleLine = true,
                    label = { Text("หน้า (1–$pages)") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val p = (text.toIntOrNull() ?: 1).coerceIn(1, pages) - 1
                    jump(p)
                    goTo = false
                }) { Text("ไป") }
            },
            dismissButton = { TextButton(onClick = { goTo = false }) { Text("ยกเลิก") } }
        )
    }
}

@Composable
private fun EdgeArrow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.padding(6.dp).size(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(AppTheme.colors.ground.copy(alpha = 0.7f)).clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) { Icon(icon, contentDescription = null, tint = AppTheme.colors.ink) }
}

@Composable
private fun Pill(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelMedium, color = AppTheme.colors.ink,
        modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(AppTheme.colors.ground.copy(alpha = 0.9f)).padding(horizontal = 14.dp, vertical = 6.dp)
    )
}

@Composable
internal fun PageImage(vm: PdfReaderViewModel, index: Int, ratio: Float, widthPx: Int, filter: ColorFilter?, thumb: Boolean = false, marks: PdfMarks? = null) {
    var bmp by remember(index) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(index, widthPx) {
        if (widthPx > 0) vm.render(index, widthPx)?.let { bmp = it.asImageBitmap() }
    }
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f / ratio.coerceAtLeast(0.05f)).background(Color(0x33FFFFFF))
    ) {
        bmp?.let {
            Image(
                it, contentDescription = if (thumb) null else "หน้า ${index + 1}",
                contentScale = ContentScale.FillBounds, colorFilter = filter, modifier = Modifier.fillMaxSize()
            )
        }
        if (marks != null) MarksOverlay(marks, index)
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportSheet(hasMarks: Boolean, pages: Int, onDismiss: () -> Unit, onSave: (Boolean) -> Unit, onShare: (Boolean) -> Unit) {
    val c = AppTheme.colors
    var shareMarks by remember { mutableStateOf(hasMarks) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            Text("ดาวน์โหลดเป็น PDF", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            ExportRow(
                Icons.Filled.PictureAsPdf, "PDF พร้อมรอยขีดเขียน",
                if (hasMarks) "ไฮไลต์ ปากกา ข้อความ โน้ต ติดอยู่ในไฟล์ · $pages หน้า" else "ยังไม่มีรอยขีดเขียน (ได้ไฟล์เหมือนต้นฉบับ)",
                enabled = hasMarks
            ) { onSave(true) }
            ExportRow(Icons.Filled.Description, "PDF ต้นฉบับ", "ไม่มีรอยขีดเขียน") { onSave(false) }
            HorizontalDivider(color = c.line)
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("แชร์ไปแอปอื่น", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (hasMarks) {
                    Text("รวมรอยขีดเขียน", style = MaterialTheme.typography.labelMedium, color = c.muted)
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = shareMarks, onCheckedChange = { shareMarks = it })
                }
            }
            ExportRow(Icons.Filled.Share, "แชร์", "ส่งไปแอปอื่น เช่น LINE อีเมล Drive") { onShare(shareMarks && hasMarks) }
            if (hasMarks) Text(
                "ไฟล์ที่มีรอยขีดเขียน แต่ละหน้าจะเป็นรูปภาพ (คัดลอก/ค้นหาตัวหนังสือในไฟล์นั้นไม่ได้) ไฟล์ต้นฉบับในแอปไม่ถูกแก้",
                style = MaterialTheme.typography.labelSmall, color = c.muted, modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@Composable
private fun ExportRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = AppTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.ground), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = if (enabled) c.ink else c.muted)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = if (enabled) c.ink else c.muted)
            Text(sub, style = MaterialTheme.typography.labelMedium, color = c.muted)
        }
    }
}
