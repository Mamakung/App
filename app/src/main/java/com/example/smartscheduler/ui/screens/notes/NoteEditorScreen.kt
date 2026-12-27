package com.example.smartscheduler.ui.screens.notes

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.smartscheduler.data.local.entity.NoteEntity
import com.example.smartscheduler.data.local.entity.NoteFolderEntity
import com.example.smartscheduler.data.repository.NoteBlock
import com.example.smartscheduler.data.repository.NoteDoc
import com.example.smartscheduler.data.repository.NoteRepository
import com.example.smartscheduler.ui.components.ConfirmDeleteDialog
import com.example.smartscheduler.ui.theme.AppTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import javax.inject.Inject

@HiltViewModel
class NoteEditorViewModel @Inject constructor(
    private val repo: NoteRepository,
    savedState: SavedStateHandle
) : ViewModel() {
    private val argId = savedState.get<Long>("id") ?: -1L
    private val argFolder = savedState.get<Long>("folder")?.takeIf { it >= 0 }

    private val _note = MutableStateFlow<NoteEntity?>(null)
    val note: StateFlow<NoteEntity?> = _note.asStateFlow()
    private val _blocks = MutableStateFlow<List<NoteBlock>>(emptyList())
    val blocks: StateFlow<List<NoteBlock>> = _blocks.asStateFlow()
    private val _saved = MutableStateFlow(true)
    val saved: StateFlow<Boolean> = _saved.asStateFlow()
    val folders: StateFlow<List<NoteFolderEntity>> = repo.observeFolders().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var saveJob: Job? = null

    // ---------- วาดบนหน้าโน้ตโดยตรง (เก็บที่ notes/<id>/ink.json) ----------
    private val drawJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private var inkJob: Job? = null
    /** เส้นบนหน้าโน้ต: x และ y เป็นสัดส่วนของความกว้างหน้า y นับจากบนสุดของเนื้อหา */
    val ink = MarkHistory { saveInkSoon() }

    private fun inkFile(noteId: Long) = java.io.File(repo.noteDir(noteId), "ink.json")
    private fun saveInkSoon() {
        inkJob?.cancel()
        inkJob = viewModelScope.launch { delay(500); writeInk() }
        scheduleSave()
    }
    private suspend fun writeInk() {
        val id = _note.value?.noteId ?: return
        val m = ink.marks.value
        withContext(Dispatchers.IO + NonCancellable) {
            runCatching {
                val f = inkFile(id)
                if (m.isEmpty()) {
                    f.delete()
                } else {
                    f.parentFile?.mkdirs()
                    val tmp = java.io.File(f.parentFile, "ink.json.tmp")
                    tmp.writeText(drawJson.encodeToString(PdfMarks.serializer(), m))
                    if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                }
                Unit
            }
        }
    }

    init {
        viewModelScope.launch {
            val n = if (argId >= 0) repo.getNote(argId) else null
            val note = n ?: NoteEntity(ownerUid = "", folderId = argFolder).let { it.copy(noteId = repo.saveNote(it)) }
            withContext(Dispatchers.IO) {
                runCatching {
                    val f = inkFile(note.noteId)
                    if (f.exists()) drawJson.decodeFromString(PdfMarks.serializer(), f.readText()) else null
                }.getOrNull()
            }?.let { ink.reset(it) }
            _note.value = note
            _blocks.value = NoteDoc.parse(note.body)
        }
    }

    fun setTitle(t: String) { _note.value = _note.value?.copy(title = t); scheduleSave() }

    fun setText(id: String, text: String) {
        _blocks.value = _blocks.value.map { if (it.id == id && it is NoteBlock.Text) it.copy(text = text) else it }
        scheduleSave()
    }

    /** แทรกรูป/ไฟล์ตรงตำแหน่งเคอร์เซอร์ (แยกข้อความเป็นสองส่วน) */
    fun insert(uri: Uri, image: Boolean, atId: String?, cursor: Int, onFail: () -> Unit) = viewModelScope.launch {
        val n = _note.value ?: return@launch
        val (path, name, size) = repo.copyIn(n.noteId, uri) ?: run { onFail(); return@launch }
        val media = if (image) NoteBlock.Image(NoteDoc.newId(), path) else NoteBlock.Attachment(NoteDoc.newId(), path, name, size)
        place(media, atId, cursor)
    }

    // ---------- กระดานวาดแบบเดิม (โน้ตเก่าที่มีกระดานอยู่แล้วยังเปิดและแก้ได้) ----------
    private val _drawings = MutableStateFlow<Map<String, DrawingData>>(emptyMap())
    val drawings: StateFlow<Map<String, DrawingData>> = _drawings.asStateFlow()
    private val drawJobs = HashMap<String, Job>()

    fun loadDrawing(path: String) {
        if (path in _drawings.value) return
        viewModelScope.launch {
            val d = withContext(Dispatchers.IO) {
                runCatching { drawJson.decodeFromString(DrawingData.serializer(), repo.fileOf(path).readText()) }.getOrDefault(DrawingData())
            }
            _drawings.value = _drawings.value + (path to d)
        }
    }

    /** บันทึกกระดานวาด ([now] = เขียนไฟล์ทันที เช่นตอนกดเสร็จ) */
    @OptIn(DelicateCoroutinesApi::class)
    fun saveDrawing(path: String, d: DrawingData, now: Boolean = false) {
        _drawings.value = _drawings.value + (path to d)
        drawJobs.remove(path)?.cancel()
        val write: suspend () -> Unit = {
            withContext(Dispatchers.IO) {
                runCatching {
                    val f = repo.fileOf(path)
                    f.parentFile?.mkdirs()
                    f.writeText(drawJson.encodeToString(DrawingData.serializer(), d))
                }
            }
        }
        if (now) GlobalScope.launch(NonCancellable) { write() }
        else drawJobs[path] = viewModelScope.launch { delay(500); write() }
        scheduleSave()
    }

    private fun place(media: NoteBlock, atId: String?, cursor: Int) {
        val list = _blocks.value.toMutableList()
        val idx = list.indexOfFirst { it.id == atId }.takeIf { it >= 0 } ?: list.lastIndex
        val target = list[idx]
        if (target is NoteBlock.Text) {
            val cut = cursor.coerceIn(0, target.text.length)
            val before = target.text.substring(0, cut).removeSuffix("\n")
            val after = target.text.substring(cut).removePrefix("\n")
            list[idx] = NoteBlock.Text(NoteDoc.newId(), before)
            list.add(idx + 1, media)
            list.add(idx + 2, NoteBlock.Text(NoteDoc.newId(), after))
        } else list.add(idx + 1, media)
        _blocks.value = NoteDoc.normalize(list)
        scheduleSave()
    }

    // ---------- แบ่งหน้า ----------

    /** หลังแทรกหน้าต่อจาก [p]: เลื่อนเส้นที่วาดในหน้าถัดๆ ไปตามไปด้วย */
    private fun shiftInkAfter(p: Int) {
        val m = ink.marks.value
        if (m.pages().none { it > p }) return
        ink.reset(PdfMarks(
            m.strokes.map { if (it.page > p) it.copy(page = it.page + 1) else it },
            m.texts.map { if (it.page > p) it.copy(page = it.page + 1) else it }
        ))
        saveInkSoon()
    }

    /** เพิ่มหน้าว่างต่อจากหน้า [after] (นับจาก 0) */
    fun addPage(after: Int) {
        val pages = NoteDoc.pages(_blocks.value).toMutableList()
        pages.add((after + 1).coerceIn(1, pages.size), listOf(NoteBlock.Text(NoteDoc.newId(), "")))
        _blocks.value = NoteDoc.joinPages(pages)
        shiftInkAfter(after)
        scheduleSave()
    }

    /** ตัดหน้าตรงเคอร์เซอร์ คืนเลขหน้าใหม่ (null = ไม่ได้อยู่ในข้อความ) */
    fun splitPage(atId: String?, cursor: Int): Int? {
        val p = NoteDoc.pages(_blocks.value).indexOfFirst { pg -> pg.any { it.id == atId } }
        if (p < 0) return null
        place(NoteBlock.PageBreak(NoteDoc.newId()), atId, cursor)
        shiftInkAfter(p)
        return p + 1
    }

    fun deletePage(p: Int) {
        val pages = NoteDoc.pages(_blocks.value).toMutableList()
        if (p !in pages.indices || pages.size < 2) return
        pages.removeAt(p).forEach { b ->
            when (b) {
                is NoteBlock.Image -> repo.fileOf(b.path).delete()
                is NoteBlock.Attachment -> repo.fileOf(b.path).delete()
                is NoteBlock.Drawing -> { drawJobs.remove(b.path)?.cancel(); _drawings.value = _drawings.value - b.path; repo.fileOf(b.path).delete() }
                else -> Unit
            }
        }
        _blocks.value = NoteDoc.joinPages(pages)
        val m = ink.marks.value
        ink.reset(PdfMarks(
            m.strokes.filter { it.page != p }.map { if (it.page > p) it.copy(page = it.page - 1) else it },
            m.texts.filter { it.page != p }.map { if (it.page > p) it.copy(page = it.page - 1) else it }
        ))
        saveInkSoon()
    }

    fun removeMedia(id: String) {
        val b = _blocks.value.firstOrNull { it.id == id } ?: return
        val path = when (b) { is NoteBlock.Image -> b.path; is NoteBlock.Attachment -> b.path; is NoteBlock.Drawing -> b.path; else -> null }
        if (b is NoteBlock.Drawing) { drawJobs.remove(b.path)?.cancel(); _drawings.value = _drawings.value - b.path }
        _blocks.value = NoteDoc.normalize(_blocks.value.filterNot { it.id == id })
        path?.let { repo.fileOf(it).delete() }
        scheduleSave()
    }

    fun move(to: Long?) = viewModelScope.launch {
        val n = _note.value ?: return@launch
        repo.moveNote(n.noteId, to); _note.value = n.copy(folderId = to)
    }

    fun delete(onDone: () -> Unit) = viewModelScope.launch {
        inkJob?.cancel(); saveJob?.cancel()
        _note.value?.let { repo.deleteNote(it.noteId) }
        _note.value = null
        onDone()
    }

    fun fileOf(path: String) = repo.fileOf(path)

    private fun scheduleSave() {
        _saved.value = false
        saveJob?.cancel()
        saveJob = viewModelScope.launch { delay(500); saveNow() }
    }

    private suspend fun saveNow() {
        val n = _note.value ?: return
        val body = NoteDoc.serialize(_blocks.value)
        val updated = n.copy(body = body, updatedAt = System.currentTimeMillis())
        repo.saveNote(updated)
        _note.value = updated
        _saved.value = true
    }

    /** ออกจากหน้า: บันทึกทันที และลบทิ้งถ้าไม่ได้เขียนอะไรเลย */
    @OptIn(DelicateCoroutinesApi::class)
    fun finish() {
        saveJob?.cancel()
        val n = _note.value ?: return
        // บรรทัดว่างท้ายหน้าที่เกิดจากการแตะแล้วไม่ได้พิมพ์ ไม่ต้องเก็บ
        val blocks = NoteDoc.joinPages(NoteDoc.pages(_blocks.value).map { pg ->
            val last = pg.lastOrNull()
            if (last is NoteBlock.Text) pg.dropLast(1) + last.copy(text = last.text.trimEnd('\n')) else pg
        })
        val empty = n.title.isBlank() && ink.marks.value.isEmpty() && blocks.all { it is NoteBlock.PageBreak || (it is NoteBlock.Text && it.text.isBlank()) }
        val inkPending = inkJob?.isActive == true
        inkJob?.cancel()
        GlobalScope.launch(NonCancellable) {
            if (!empty && inkPending) writeInk()
            if (empty) repo.deleteNote(n.noteId)
            else repo.saveNote(n.copy(body = NoteDoc.serialize(blocks), updatedAt = if (_saved.value) n.updatedAt else System.currentTimeMillis()))
        }
    }
}

// ---------- แก้ข้อความ ----------

private fun lineStartOf(text: String, i: Int): Int = if (i <= 0) 0 else text.lastIndexOf('\n', i - 1) + 1
private fun lineEndOf(text: String, i: Int): Int = text.indexOf('\n', i).let { if (it < 0) text.length else it }

private fun prefixOf(line: String): String? = NoteDoc.prefixes.firstOrNull { line.startsWith(it) }

/** สลับคำนำหน้าบรรทัด (หัวข้อ / รายการติ๊ก / จุด) ทุกบรรทัดที่เลือก */
private fun togglePrefix(v: TextFieldValue, prefix: String): TextFieldValue {
    val t = v.text
    val start = lineStartOf(t, v.selection.min)
    val end = lineEndOf(t, v.selection.max)
    val lines = t.substring(start, end).split("\n")
    val isCheck = prefix == NoteDoc.CHECK
    val allHave = lines.all { l -> if (isCheck) l.startsWith(NoteDoc.CHECK) || l.startsWith(NoteDoc.CHECKED) else l.startsWith(prefix) }
    val newLines = lines.map { l ->
        val bare = prefixOf(l)?.let { l.removePrefix(it) } ?: l
        if (allHave) bare else prefix + bare
    }
    val replaced = newLines.joinToString("\n")
    val text = t.substring(0, start) + replaced + t.substring(end)
    val delta = replaced.length - (end - start)
    val cursor = if (v.selection.collapsed) (v.selection.start + if (lines.size == 1) delta else 0).coerceIn(start, start + replaced.length)
        else start + replaced.length
    return TextFieldValue(text, TextRange(cursor))
}

/** ครอบคำที่เลือกด้วยเครื่องหมาย (** = ตัวหนา, _ = ตัวเอียง) กดซ้ำ = เอาออก */
private fun wrap(v: TextFieldValue, mark: String): TextFieldValue {
    val t = v.text
    val s = v.selection.min
    val e = v.selection.max
    if (s == e) {
        return TextFieldValue(t.substring(0, s) + mark + mark + t.substring(s), TextRange(s + mark.length))
    }
    val wrapped = s >= mark.length && t.startsWith(mark, s - mark.length) && t.startsWith(mark, e)
    return if (wrapped) {
        TextFieldValue(t.substring(0, s - mark.length) + t.substring(s, e) + t.substring(e + mark.length), TextRange(s - mark.length, e - mark.length))
    } else {
        TextFieldValue(t.substring(0, s) + mark + t.substring(s, e) + mark + t.substring(e), TextRange(s + mark.length, e + mark.length))
    }
}

/** กด Enter บนบรรทัดรายการ: ต่อคำนำหน้าให้ / บรรทัดว่าง = ออกจากรายการ */
private fun continueList(old: TextFieldValue, new: TextFieldValue): TextFieldValue {
    val c = new.selection.start
    if (!new.selection.collapsed || new.text.length != old.text.length + 1 || c <= 0 || new.text[c - 1] != '\n') return new
    val t = new.text
    val prevStart = lineStartOf(t, c - 1)
    val prevLine = t.substring(prevStart, c - 1)
    val p = prefixOf(prevLine) ?: return new
    if (p == NoteDoc.HEADING) return new
    val cont = if (p == NoteDoc.CHECKED) NoteDoc.CHECK else p
    return if (prevLine == p) {
        // รายการว่าง: เอาคำนำหน้าและบรรทัดใหม่ออก
        TextFieldValue(t.substring(0, prevStart) + t.substring(c), TextRange(prevStart))
    } else {
        TextFieldValue(t.substring(0, c) + cont + t.substring(c), TextRange(c + cont.length))
    }
}

/** แสดงรูปแบบ: หัวข้อใหญ่, ติ๊กแล้วขีดฆ่า, **ตัวหนา**, _ตัวเอียง_ (เครื่องหมายแสดงจางๆ ตำแหน่งตัวอักษรไม่เปลี่ยน) */
private class NoteFormatting(val ink: Color, val muted: Color, val check: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val t = text.text
        val b = AnnotatedString.Builder(t)
        var i = 0
        for (line in t.split("\n")) {
            val p = prefixOf(line)
            when (p) {
                NoteDoc.HEADING -> {
                    b.addStyle(SpanStyle(color = muted, fontSize = 13.sp), i, i + 2)
                    b.addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp), i + 2, i + line.length)
                }
                NoteDoc.CHECK -> b.addStyle(SpanStyle(color = muted, fontSize = 19.sp), i, i + 1)
                NoteDoc.CHECKED -> {
                    b.addStyle(SpanStyle(color = check, fontSize = 19.sp), i, i + 1)
                    b.addStyle(SpanStyle(color = muted, textDecoration = TextDecoration.LineThrough), i + 2, i + line.length)
                }
                NoteDoc.BULLET -> b.addStyle(SpanStyle(color = muted, fontWeight = FontWeight.Bold), i, i + 1)
            }
            Regex("""\*\*(.+?)\*\*""").findAll(line).forEach { m ->
                val s = i + m.range.first
                val e = i + m.range.last + 1
                b.addStyle(SpanStyle(color = muted.copy(alpha = 0.5f)), s, s + 2)
                b.addStyle(SpanStyle(fontWeight = FontWeight.Bold), s + 2, e - 2)
                b.addStyle(SpanStyle(color = muted.copy(alpha = 0.5f)), e - 2, e)
            }
            Regex("""(?<![\w*])_(.+?)_(?!\w)""").findAll(line).forEach { m ->
                val s = i + m.range.first
                val e = i + m.range.last + 1
                b.addStyle(SpanStyle(color = muted.copy(alpha = 0.5f)), s, s + 1)
                b.addStyle(SpanStyle(fontStyle = FontStyle.Italic), s + 1, e - 1)
                b.addStyle(SpanStyle(color = muted.copy(alpha = 0.5f)), e - 1, e)
            }
            i += line.length + 1
        }
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }
}

@Composable
fun NoteEditorScreen(onBack: () -> Unit, viewModel: NoteEditorViewModel = hiltViewModel()) {
    val c = AppTheme.colors
    val context = LocalContext.current
    val note by viewModel.note.collectAsState()
    val blocks by viewModel.blocks.collectAsState()
    val saved by viewModel.saved.collectAsState()
    val folders by viewModel.folders.collectAsState()

    // สถานะช่องพิมพ์แต่ละส่วน (เก็บตำแหน่งเคอร์เซอร์)
    val fields = remember { mutableStateMapOf<String, TextFieldValue>() }
    var activeId by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<NoteBlock?>(null) }
    var drawing by remember { mutableStateOf<NoteBlock.Drawing?>(null) }
    val drawings by viewModel.drawings.collectAsState()
    val firstFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    // ---- วาด/เขียนลายมือในหน้าโน้ตเลย (ไม่เปิดหน้าใหม่) ----
    val drawTools = rememberMarkTools(MarkTool.PEN)
    var drawText by remember { mutableStateOf<MarkTextEdit?>(null) }
    val drawLoaded = drawing?.let { drawings[it.path] != null } ?: false
    val drawHistory = remember(drawing?.path, drawLoaded) {
        val b = drawing ?: return@remember null
        val d = drawings[b.path] ?: return@remember null
        MarkHistory(d.marks) { m -> viewModel.saveDrawing(b.path, (viewModel.drawings.value[b.path] ?: d).copy(marks = m)) }
    }

    // ---- วาดบนพื้นหน้าโน้ตตรงๆ (ไม่มีกระดาษ) ----
    var inkMode by remember { mutableStateOf(false) }
    val ink by viewModel.ink.marks.collectAsState()
    var viewport by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    // โหมดมืด: ปากกาสีเข้มและน้ำเงินมองไม่เห็นบนพื้นดำ จึงแสดงเป็นสีสว่างแทน (ข้อมูลที่เก็บไม่เปลี่ยน)
    val inkColor: ((Int) -> Int)? = remember(c) {
        if (!c.dark) null else ({ v: Int ->
            when (v) { MarkColors[5] -> c.ink.toArgb(); MarkColors[3] -> 0xFF8FA0FF.toInt(); else -> v }
        })
    }
    // ---- แบ่งหน้า ----
    val pages = remember(blocks) { NoteDoc.pages(blocks) }
    val rects = remember { mutableStateMapOf<Int, PageRect>() }
    var goPage by remember { mutableStateOf<Int?>(null) }
    var deletingPage by remember { mutableStateOf<Int?>(null) }
    val spots = remember { HashMap<String, TextSpot>() }
    LaunchedEffect(goPage, pages.size) {
        val p = goPage ?: return@LaunchedEffect
        if (p >= pages.size) return@LaunchedEffect
        delay(80) // รอจัดวางหน้าใหม่ก่อน
        rects[p]?.let { scroll.animateScrollTo(it.top.toInt()) }
        goPage = null
    }
    // ขอบล่างของสิ่งที่วาดในแต่ละหน้า (พิกเซล) ให้หน้ายาวพอ
    val inkBottom = remember(ink, viewport.width, pages.size) {
        val w = viewport.width.toFloat()
        val y = FloatArray(pages.size)
        ink.strokes.forEach { s ->
            if (s.page in y.indices) { var i = 1; while (i < s.pts.size) { y[s.page] = maxOf(y[s.page], s.pts[i] * w); i += 2 } }
        }
        if (w > 0f) ink.texts.forEach { t -> if (t.page in y.indices) y[t.page] = maxOf(y[t.page], MarkPainter.bounds(t, w, w).bottom) }
        y.toList()
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    fun startInk() {
        focusManager.clearFocus()
        keyboard?.hide()
        inkMode = true
    }
    fun startDrawing(b: NoteBlock.Drawing) {
        focusManager.clearFocus()
        keyboard?.hide()
        drawing = b
    }
    fun finishDrawing() {
        val b = drawing ?: return
        drawing = null
        drawText = null
        val d = viewModel.drawings.value[b.path]
        // ไม่ได้เขียนอะไร = เอากระดานออก
        if (d == null || d.marks.isEmpty()) viewModel.removeMedia(b.id) else viewModel.saveDrawing(b.path, d, now = true)
    }

    fun leave() { finishDrawing(); viewModel.finish(); onBack() }
    BackHandler { leave() }
    BackHandler(enabled = drawing != null) { finishDrawing() }
    BackHandler(enabled = inkMode) { inkMode = false }
    fun cursorAt(): Pair<String?, Int> {
        val id = activeId ?: blocks.lastOrNull { it is NoteBlock.Text }?.id
        return id to (fields[id]?.selection?.max ?: (blocks.firstOrNull { it.id == id } as? NoteBlock.Text)?.text?.length ?: 0)
    }
    /** แตะที่ว่างใต้ข้อความของหน้า: เติมบรรทัดว่างให้ถึงบรรทัดที่แตะ แล้ววางเคอร์เซอร์ตรงนั้น */
    fun typeAtLine(b: NoteBlock.Text, page: TextSpot, y: Float) {
        val spot = spots[b.id] ?: return
        val pc = page.coords?.takeIf { it.isAttached } ?: return
        val tc = spot.coords?.takeIf { it.isAttached } ?: return
        val bottom = pc.localPositionOf(tc, androidx.compose.ui.geometry.Offset.Zero).y + (spot.layout?.size?.height ?: return)
        val lineH = with(density) { 26.sp.toPx() }
        if (y < bottom) return
        val add = ((y - bottom) / lineH).toInt() + 1
        val text = (fields[b.id]?.text ?: b.text) + "\n".repeat(add)
        fields[b.id] = TextFieldValue(text, TextRange(text.length))
        viewModel.setText(b.id, text)
        runCatching { spot.focus.requestFocus() }
        keyboard?.show()
    }
    fun edit(transform: (TextFieldValue) -> TextFieldValue) {
        val id = activeId ?: blocks.firstOrNull { it is NoteBlock.Text }?.id ?: return
        val cur = fields[id] ?: TextFieldValue((blocks.firstOrNull { it.id == id } as? NoteBlock.Text)?.text ?: "")
        val v = transform(cur)
        fields[id] = v
        viewModel.setText(id, v.text)
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { val (id, cur) = cursorAt(); viewModel.insert(uri, true, id, cur) { Toast.makeText(context, "เพิ่มรูปไม่ได้", Toast.LENGTH_SHORT).show() } }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { val (id, cur) = cursorAt(); viewModel.insert(uri, false, id, cur) { Toast.makeText(context, "แนบไฟล์ไม่ได้", Toast.LENGTH_SHORT).show() } }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(c.ground)) {
        // แถบบน
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { leave() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "กลับ") }
            val folderName = folders.firstOrNull { it.folderId == note?.folderId }?.name ?: "สมุด"
            Text(folderName, style = MaterialTheme.typography.labelLarge, color = c.muted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (saved) "บันทึกแล้ว" else "กำลังบันทึก…", style = MaterialTheme.typography.labelMedium, color = c.muted)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "ตัวเลือกบันทึก") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("แบ่งหน้าตรงเคอร์เซอร์") }, leadingIcon = { Icon(Icons.Filled.ContentCut, null) }, onClick = {
                        menu = false
                        val (id, cur) = cursorAt()
                        viewModel.splitPage(id, cur)?.let { goPage = it }
                    })
                    DropdownMenuItem(text = { Text("ย้ายไปโฟลเดอร์") }, leadingIcon = { Icon(Icons.Filled.DriveFileMove, null) }, onClick = { menu = false; moving = true })
                    DropdownMenuItem(text = { Text("ลบบันทึก", color = MaterialTheme.colorScheme.error) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) }, onClick = { menu = false; confirmDelete = true })
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewport = it }) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        pages.forEachIndexed { pi, pageBlocks -> key(pageBlocks.firstOrNull()?.id ?: pi) {
        val lastText = pageBlocks.lastOrNull() as? NoteBlock.Text
        val pageSpot = remember { TextSpot() }
        val tapEmpty by rememberUpdatedState { y: Float -> lastText?.let { typeAtLine(it, pageSpot, y) }; Unit }
        Box(
            Modifier.fillMaxWidth()
                .onGloballyPositioned { co ->
                    pageSpot.coords = co
                    val r = PageRect(co.positionInParent().y, co.size.height.toFloat())
                    if (rects[pi] != r) rects[pi] = r
                }
                .heightIn(min = with(density) { maxOf(viewport.width * PAGE_RATIO, inkBottom.getOrElse(pi) { 0f }).toInt().toDp() })
                // แตะที่ว่างใต้ข้อความ = พิมพ์ตรงบรรทัดนั้น
                .pointerInput(Unit) { detectTapGestures { tapEmpty(it.y) } }
        ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            if (pi == 0) {
                var title by remember(note?.noteId) { mutableStateOf(note?.title ?: "") }
                LaunchedEffect(note?.noteId) { title = note?.title ?: "" }
                Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    if (title.isEmpty()) Text("ชื่อบันทึก", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = c.muted)
                    BasicTextField(
                        value = title,
                        onValueChange = { title = it.take(120); viewModel.setTitle(title) },
                        textStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold, color = c.ink),
                        cursorBrush = SolidColor(c.ink),
                        modifier = Modifier.fillMaxWidth().focusRequester(firstFocus).semantics { contentDescription = "ชื่อบันทึก" }
                    )
                }
            }
            pageBlocks.forEach { b -> key(b.id) {
                when (b) {
                    is NoteBlock.Text -> TextBlock(
                        block = b,
                        value = fields[b.id] ?: TextFieldValue(b.text),
                        placeholder = if (blocks.size == 1 && !inkMode && ink.isEmpty()) "เริ่มเขียน… (หัวข้อ ตัวหนา รายการติ๊ก ใช้แถบด้านล่าง)" else null,
                        onChange = { v -> fields[b.id] = v; viewModel.setText(b.id, v.text) },
                        onFocus = { activeId = b.id; if (drawing != null) finishDrawing() },
                        spot = spots.getOrPut(b.id) { TextSpot() }
                    )
                    is NoteBlock.Image -> ImageBlock(viewModel.fileOf(b.path), onRemove = { removing = b })
                    is NoteBlock.Attachment -> AttachmentBlock(b, onOpen = {
                        val f = viewModel.fileOf(b.path)
                        runCatching {
                            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
                            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
                            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }.onFailure { Toast.makeText(context, "ไม่มีแอปที่เปิดไฟล์นี้ได้", Toast.LENGTH_SHORT).show() }
                    }, onRemove = { removing = b })
                    is NoteBlock.Drawing -> {
                        LaunchedEffect(b.path) { viewModel.loadDrawing(b.path) }
                        val active = drawing?.id == b.id && drawHistory != null
                        DrawingBlock(
                            data = drawings[b.path],
                            active = active,
                            onOpen = { if (drawing != null) finishDrawing(); startDrawing(b) },
                            onRemove = { removing = b }
                        ) {
                            if (active) MarkSurface(drawHistory!!, 0, drawTools, onTextRequest = { drawText = it })
                        }
                    }
                    is NoteBlock.PageBreak -> Unit // แยกออกเป็นหน้าแล้ว
                }
            } }
        }
        // เส้นที่วาดไว้ เลื่อนไปพร้อมเนื้อหา (ไม่รับนิ้ว พิมพ์/แตะข้อความข้างใต้ได้ปกติ)
        if (!inkMode && ink.hasPage(pi)) Canvas(Modifier.matchParentSize()) {
            drawIntoCanvas { MarkPainter.draw(it.nativeCanvas, ink, pi, size.width, size.width, null, inkColor) }
        }
        }
        if (pages.size > 1) PageStrip(
            number = pi + 1, total = pages.size,
            onInsert = { viewModel.addPage(pi); goPage = pi + 1 },
            onDelete = { deletingPage = pi }
        )
        } }
        TextButton(
            onClick = { viewModel.addPage(pages.lastIndex); goPage = pages.size },
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 12.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("เพิ่มหน้า", color = c.muted)
        }
        }
        // กำลังวาด: ชั้นรับนิ้วอยู่นิ่งทับทั้งหน้า
        if (inkMode) MarkSurface(
            viewModel.ink, 0, drawTools, onTextRequest = { drawText = it },
            scrollY = { scroll.value.toFloat() },
            pageRects = { List(pages.size) { rects[it] ?: PageRect(0f, 0f) } },
            onPan = { dy -> scroll.dispatchRawDelta(-dy) },
            mapColor = inkColor
        )
        }

        val dh = if (inkMode) viewModel.ink else drawHistory
        val db = if (inkMode) null else drawing
        if (dh != null && (inkMode || db != null)) {
            // แถบวาด: แทนแถบจัดรูปแบบตอนกำลังวาด
            val canUndo by dh.canUndo.collectAsState()
            val canRedo by dh.canRedo.collectAsState()
            val paper = db?.let { drawings[it.path]?.paperStyle } ?: PaperStyle.LINES
            Surface(color = c.surface) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = dh::undo, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "ย้อนกลับ") }
                        IconButton(onClick = dh::redo, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "ทำซ้ำ") }
                        Spacer(Modifier.weight(1f))
                        if (inkMode) IconButton(onClick = { viewModel.addPage(pages.lastIndex); goPage = pages.size }) {
                            Icon(Icons.Filled.NoteAdd, contentDescription = "เพิ่มหน้า")
                        }
                        if (db != null) IconButton(onClick = {
                            val d = drawings[db.path] ?: return@IconButton
                            val next = PaperStyle.values()[(paper.ordinal + 1) % PaperStyle.values().size]
                            viewModel.saveDrawing(db.path, d.copy(paper = next.name))
                        }) {
                            Icon(
                                when (paper) { PaperStyle.PLAIN -> Icons.Filled.CropSquare; PaperStyle.LINES -> Icons.Filled.FormatLineSpacing; PaperStyle.GRID -> Icons.Filled.GridOn },
                                contentDescription = "พื้นกระดาน: ${paper.label} (แตะเพื่อเปลี่ยน)"
                            )
                        }
                        Button(
                            onClick = { if (inkMode) { inkMode = false; drawText = null } else finishDrawing() },
                            colors = ButtonDefaults.buttonColors(containerColor = c.ink, contentColor = c.surface),
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("เสร็จ")
                        }
                    }
                    MarkToolPanel(drawTools, multiPage = false, twoFingerScroll = inkMode, mapColor = if (inkMode) inkColor else null)
                }
            }
        } else {
        // แถบเครื่องมือ (อยู่เหนือคีย์บอร์ด)
        Surface(color = c.surface) {
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                ToolButton(Icons.Filled.Title, "หัวข้อ") { edit { togglePrefix(it, NoteDoc.HEADING) } }
                ToolButton(Icons.Filled.FormatBold, "ตัวหนา") { edit { wrap(it, "**") } }
                ToolButton(Icons.Filled.FormatItalic, "ตัวเอียง") { edit { wrap(it, "_") } }
                ToolButton(Icons.Filled.CheckBox, "รายการติ๊ก") { edit { togglePrefix(it, NoteDoc.CHECK) } }
                ToolButton(Icons.AutoMirrored.Filled.FormatListBulleted, "รายการจุด") { edit { togglePrefix(it, NoteDoc.BULLET) } }
                ToolButton(Icons.Filled.Draw, "เขียน/วาด") { if (note != null) startInk() }
                ToolButton(Icons.Filled.Image, "แทรกรูป") { pickImage.launch("image/*") }
                ToolButton(Icons.Filled.AttachFile, "แนบไฟล์") { pickFile.launch(arrayOf("*/*")) }
            }
        }
        }
    }

    drawText?.let { e -> (if (inkMode) viewModel.ink else drawHistory)?.let { h -> MarkTextDialog(h, drawTools, e) { drawText = null } } }
    }

    // บันทึกใหม่: โฟกัสที่ชื่อเลย
    LaunchedEffect(note?.noteId) {
        if (note != null && note?.title.isNullOrEmpty() && blocks.all { it !is NoteBlock.Text || it.text.isEmpty() }) {
            delay(150); runCatching { firstFocus.requestFocus() }
        }
    }

    if (moving) {
        MoveDialog(folders = folders, current = note?.folderId, blocked = emptySet(), onPick = { viewModel.move(it); moving = false }, onDismiss = { moving = false })
    }
    deletingPage?.let { p ->
        ConfirmDeleteDialog(
            title = "ลบหน้า ${p + 1}",
            message = "ข้อความ รูป ไฟล์แนบ และสิ่งที่วาดในหน้านี้จะถูกลบ ย้อนกลับไม่ได้",
            confirmText = "ลบ",
            onConfirm = { deletingPage = null; viewModel.deletePage(p) },
            onDismiss = { deletingPage = null }
        )
    }
    if (confirmDelete) {
        ConfirmDeleteDialog(
            title = "ลบบันทึกนี้",
            message = "ลบแล้วย้อนกลับไม่ได้ รูป ไฟล์แนบ และสิ่งที่วาดไว้จะถูกลบด้วย",
            confirmText = "ลบ",
            onConfirm = { confirmDelete = false; viewModel.delete(onBack) },
            onDismiss = { confirmDelete = false }
        )
    }
    removing?.let { b ->
        ConfirmDeleteDialog(
            title = when (b) { is NoteBlock.Image -> "เอารูปออก"; is NoteBlock.Drawing -> "ลบลายมือ/ภาพวาด"; else -> "เอาไฟล์แนบออก" },
            message = if (b is NoteBlock.Drawing) "ลบแล้วย้อนกลับไม่ได้" else "ไฟล์ที่เก็บไว้ในบันทึกจะถูกลบ (ไฟล์ต้นฉบับในโทรศัพท์ยังอยู่)",
            confirmText = if (b is NoteBlock.Drawing) "ลบ" else "เอาออก",
            onConfirm = { viewModel.removeMedia(b.id); removing = null },
            onDismiss = { removing = null }
        )
    }
}

@Composable
private fun ToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label, tint = AppTheme.colors.ink) }
}

/** สัดส่วนหน้าโน้ต สูง/กว้าง (เท่ากระดาษ A4) */
private const val PAGE_RATIO = 1.414f

/** ตำแหน่งของช่องพิมพ์/หน้า ไว้คำนวณว่าแตะตรงบรรทัดไหน */
private class TextSpot {
    var coords: androidx.compose.ui.layout.LayoutCoordinates? = null
    var layout: TextLayoutResult? = null
    val focus = FocusRequester()
}

/** แถบคั่นใต้แต่ละหน้า: เลขหน้า + แทรก/ลบหน้า */
@Composable
private fun PageStrip(number: Int, total: Int, onInsert: () -> Unit, onDelete: () -> Unit) {
    val c = AppTheme.colors
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(c.surface).padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("หน้า $number / $total", style = MaterialTheme.typography.labelMedium, color = c.muted, modifier = Modifier.weight(1f))
        Box {
            IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreHoriz, contentDescription = "ตัวเลือกหน้า $number", tint = c.muted) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("แทรกหน้าต่อจากหน้านี้") }, leadingIcon = { Icon(Icons.Filled.Add, null) }, onClick = { open = false; onInsert() })
                DropdownMenuItem(text = { Text("ลบหน้านี้", color = MaterialTheme.colorScheme.error) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) }, onClick = { open = false; onDelete() })
            }
        }
    }
}

@Composable
private fun TextBlock(
    block: NoteBlock.Text,
    value: TextFieldValue,
    placeholder: String?,
    onChange: (TextFieldValue) -> Unit,
    onFocus: () -> Unit,
    spot: TextSpot
) {
    val c = AppTheme.colors
    val formatting = remember(c) { NoteFormatting(c.ink, c.muted, c.rest) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    Box(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        if (value.text.isEmpty() && placeholder != null) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = c.muted)
        BasicTextField(
            value = value,
            onValueChange = { change(continueList(current, it)) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink, lineHeight = 26.sp),
            cursorBrush = SolidColor(c.ink),
            visualTransformation = formatting,
            onTextLayout = { layout = it; spot.layout = it },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 32.dp)
                .onGloballyPositioned { spot.coords = it }
                .focusRequester(spot.focus)
                .onFocusChanged { if (it.isFocused) onFocus() }
                // แตะช่องติ๊กหน้าบรรทัด = ติ๊ก/เอาติ๊กออก
                .pointerInputCheckbox(
                    layout = { layout },
                    text = { current.text },
                    onToggle = { lineStart ->
                        val t = current.text
                        val newText = if (t.startsWith(NoteDoc.CHECK, lineStart))
                            t.substring(0, lineStart) + NoteDoc.CHECKED + t.substring(lineStart + 2)
                        else t.substring(0, lineStart) + NoteDoc.CHECK + t.substring(lineStart + 2)
                        change(current.copy(text = newText))
                    }
                )
        )
    }
}

private fun Modifier.pointerInputCheckbox(layout: () -> TextLayoutResult?, text: () -> String, onToggle: (Int) -> Unit) =
    this.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val l = layout() ?: return@awaitEachGesture
            val t = text()
            val off = l.getOffsetForPosition(down.position).coerceIn(0, t.length)
            val ls = lineStartOf(t, off)
            val isBox = t.startsWith(NoteDoc.CHECK, ls) || t.startsWith(NoteDoc.CHECKED, ls)
            if (!isBox) return@awaitEachGesture
            val boxRight = l.getHorizontalPosition((ls + 2).coerceAtMost(t.length), true)
            val line = l.getLineForOffset(ls)
            val inLine = down.position.y in l.getLineTop(line)..l.getLineBottom(line)
            if (down.position.x > boxRight + 8f || !inLine) return@awaitEachGesture
            down.consume()
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                ev.changes.forEach { it.consume() }
                if (ev.changes.all { !it.pressed }) break
            }
            onToggle(ls)
        }
    }

@Composable
private fun ImageBlock(file: java.io.File, onRemove: () -> Unit) {
    val c = AppTheme.colors
    var bmp by remember(file.path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(file.path) {
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, o)
                var sample = 1
                while (o.outWidth / sample > 1600) sample *= 2
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val b = bmp
        if (b != null) Image(
            b, contentDescription = "รูปในบันทึก", contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        ) else Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(12.dp)).background(c.surface), contentAlignment = Alignment.Center) {
            Text("กำลังโหลดรูป…", color = c.muted, style = MaterialTheme.typography.bodySmall)
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(6.dp).size(32.dp).clip(CircleShape).background(Color(0x99000000)).clickable(onClick = onRemove),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Filled.Close, contentDescription = "เอารูปออก", tint = Color.White, modifier = Modifier.size(18.dp)) }
    }
}

@Composable
private fun AttachmentBlock(b: NoteBlock.Attachment, onOpen: () -> Unit, onRemove: () -> Unit) {
    val c = AppTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(c.surface).clickable(onClick = onOpen).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.AttachFile, contentDescription = null, tint = c.ink, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(b.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sizeLabel(b.size), style = MaterialTheme.typography.labelSmall, color = c.muted)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, contentDescription = "เอาไฟล์แนบออก", tint = c.muted) }
    }
}

private fun sizeLabel(bytes: Long) = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes B"
}
