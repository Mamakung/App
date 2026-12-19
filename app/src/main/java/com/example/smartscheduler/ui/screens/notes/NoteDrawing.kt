package com.example.smartscheduler.ui.screens.notes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.FormatLineSpacing
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.smartscheduler.ui.theme.AppTheme
import kotlinx.serialization.Serializable

/** พื้นกระดาน: ว่าง / เส้นบรรทัด / ตาราง */
enum class PaperStyle(val label: String) { PLAIN("ว่าง"), LINES("เส้นบรรทัด"), GRID("ตาราง") }

/** ลายมือ/ภาพวาดในโน้ต 1 กระดาน (ใช้รอยแบบเดียวกับ PDF หน้าที่ 0) */
@Serializable
data class DrawingData(
    /** สูง/กว้าง */
    val ratio: Float = 1.25f,
    val paper: String = PaperStyle.LINES.name,
    val marks: PdfMarks = PdfMarks()
) {
    val paperStyle get() = runCatching { PaperStyle.valueOf(paper) }.getOrDefault(PaperStyle.LINES)
}

private val PaperColor = Color(0xFFFFFFFF)
private val RuleColor = Color(0xFFD6E0EA)

private fun DrawScope.drawPaper(style: PaperStyle) {
    drawRect(PaperColor)
    val step = size.width / 16f
    if (style == PaperStyle.PLAIN) return
    var y = step * 1.5f
    while (y < size.height) { drawLine(RuleColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.2f); y += step }
    if (style == PaperStyle.GRID) {
        var x = step
        while (x < size.width) { drawLine(RuleColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.2f); x += step }
    }
}

/** กระดานในหน้าโน้ต: แตะเพื่อเปิดเขียนต่อ */
@Composable
fun DrawingBlock(data: DrawingData?, onOpen: () -> Unit, onRemove: () -> Unit) {
    val c = AppTheme.colors
    val ratio = data?.ratio ?: 1.25f
    Box(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .aspectRatio(1f / ratio)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, c.line, RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen)
            .semantics { contentDescription = "ลายมือ/ภาพวาด แตะเพื่อแก้" }
    ) {
        if (data != null) Canvas(Modifier.fillMaxSize()) {
            drawPaper(data.paperStyle)
            drawIntoCanvas { MarkPainter.draw(it.nativeCanvas, data.marks, 0, size.width, size.height) }
        }
        if (data == null || data.marks.isEmpty()) Row(
            Modifier.align(Alignment.Center).clip(RoundedCornerShape(20.dp)).background(c.ground).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Draw, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("แตะเพื่อเขียนหรือวาด", style = MaterialTheme.typography.labelMedium, color = c.muted)
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(6.dp).size(32.dp).clip(CircleShape).background(Color(0x99000000)).clickable(onClick = onRemove),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Filled.Close, contentDescription = "ลบลายมือ/ภาพวาด", tint = Color.White, modifier = Modifier.size(18.dp)) }
    }
}

/** กระดานเขียน/วาดเต็มจอ: เครื่องมือชุดเดียวกับ PDF + เลือกพื้นกระดาน */
@Composable
fun DrawingBoard(initial: DrawingData, onSave: (DrawingData) -> Unit, onDone: (DrawingData) -> Unit) {
    var paper by remember { mutableStateOf(initial.paperStyle) }
    val paperNow by rememberUpdatedState(paper)
    val saveNow by rememberUpdatedState(onSave)
    val history = remember { MarkHistory(initial.marks) { m -> saveNow(initial.copy(paper = paperNow.name, marks = m)) } }
    fun current() = initial.copy(paper = paper.name, marks = history.marks.value)

    MarkEditor(
        history = history,
        pages = 1,
        startPage = 0,
        ratioOf = { initial.ratio },
        defaultTool = MarkTool.PEN,
        onDone = { onDone(current()) },
        extraTop = {
            IconButton(onClick = {
                paper = PaperStyle.values()[(paper.ordinal + 1) % PaperStyle.values().size]
                onSave(current())
            }) {
                Icon(
                    when (paper) { PaperStyle.PLAIN -> Icons.Filled.CropSquare; PaperStyle.LINES -> Icons.Filled.FormatLineSpacing; PaperStyle.GRID -> Icons.Filled.GridOn },
                    contentDescription = "พื้นกระดาน: ${paper.label} (แตะเพื่อเปลี่ยน)"
                )
            }
        }
    ) { _, _ ->
        Canvas(Modifier.fillMaxSize()) { drawPaper(paper) }
    }
}
