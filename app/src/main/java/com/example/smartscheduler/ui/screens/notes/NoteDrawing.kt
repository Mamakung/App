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
import androidx.compose.material3.Icon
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

/** กระดานในหน้าโน้ต: แตะเพื่อเขียนต่อ · ตอนกำลังวาด ([active]) ชั้นวาดจาก [surface] จะรับนิ้ว */
@Composable
fun DrawingBlock(
    data: DrawingData?,
    active: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    surface: @Composable BoxScope.() -> Unit = {}
) {
    val c = AppTheme.colors
    val ratio = data?.ratio ?: 1.25f
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .aspectRatio(1f / ratio)
            .clip(shape)
            .border(if (active) 2.dp else 1.dp, if (active) c.ink else c.line, shape)
            .then(if (active) Modifier else Modifier.clickable(onClick = onOpen))
            .semantics { contentDescription = if (active) "กระดานวาด กำลังเขียน" else "ลายมือ/ภาพวาด แตะเพื่อเขียนต่อ" }
    ) {
        if (data != null) Canvas(Modifier.fillMaxSize()) {
            drawPaper(data.paperStyle)
            if (!active) drawIntoCanvas { MarkPainter.draw(it.nativeCanvas, data.marks, 0, size.width, size.height) }
        }
        if (active) surface()
        else {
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
}
