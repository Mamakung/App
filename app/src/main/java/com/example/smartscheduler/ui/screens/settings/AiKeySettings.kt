package com.example.smartscheduler.ui.screens.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.smartscheduler.importer.AiTimetableReader
import com.example.smartscheduler.ui.components.ConfirmDeleteDialog
import com.example.smartscheduler.ui.components.Hint
import com.example.smartscheduler.ui.theme.AppTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** สถานะการตรวจ key: null = ยังไม่ตรวจ */
sealed interface KeyCheck {
    data object Checking : KeyCheck
    data object Ok : KeyCheck
    data class Fail(val message: String) : KeyCheck
}

@HiltViewModel
class AiKeyViewModel @Inject constructor(private val ai: AiTimetableReader) : ViewModel() {
    private val _key = MutableStateFlow(ai.apiKey)
    val key: StateFlow<String> = _key.asStateFlow()
    private val _check = MutableStateFlow<KeyCheck?>(null)
    val check: StateFlow<KeyCheck?> = _check.asStateFlow()

    fun refresh() { _key.value = ai.apiKey; _check.value = null }

    /** บันทึกแล้วตรวจทันที */
    fun save(k: String) {
        ai.apiKey = k
        _key.value = ai.apiKey
        test()
    }

    fun test() {
        _check.value = KeyCheck.Checking
        viewModelScope.launch {
            _check.value = ai.testKey(ai.apiKey)?.let { KeyCheck.Fail(it) } ?: KeyCheck.Ok
        }
    }

    fun delete() { ai.apiKey = ""; _key.value = ""; _check.value = null }
}

/** ซ่อน key ให้เหลือหัวท้าย เช่น sk-ant-…a1B2 */
fun maskKey(k: String): String = if (k.length <= 14) "••••" else k.take(7) + "…" + k.takeLast(4)

/** หน้าต่าง "AI อ่านตาราง": วาง key ของตัวเอง, ซ่อน/แสดง, ทดสอบ, ลบ */
@Composable
fun AiKeyDialog(viewModel: AiKeyViewModel, onDismiss: () -> Unit) {
    val c = AppTheme.colors
    val context = LocalContext.current
    val saved by viewModel.key.collectAsState()
    val check by viewModel.check.collectAsState()
    var text by remember { mutableStateOf(saved) }
    var show by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val changed = text.trim() != saved

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("AI อ่านตาราง") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "ใช้ Claude API key ของคุณเอง ให้ AI อ่านรูปหรือ PDF ของตาราง key เก็บในเครื่องนี้เท่านั้น ไม่ส่งไปที่อื่นนอกจาก Anthropic",
                    style = MaterialTheme.typography.bodySmall, color = c.muted
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.trim() },
                    label = { Text("API key") },
                    placeholder = { Text("sk-ant-…") },
                    singleLine = true,
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = if (show) "ซ่อน key" else "แสดง key")
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                when (val k = check) {
                    KeyCheck.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp)); Text("กำลังตรวจ…", style = MaterialTheme.typography.bodySmall)
                    }
                    KeyCheck.Ok -> Text("✓ ใช้ได้", color = c.rest, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    is KeyCheck.Fail -> Text(k.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    null -> {}
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (saved.isNotEmpty() && !changed) {
                        OutlinedButton(onClick = viewModel::test, shape = RoundedCornerShape(12.dp)) { Text("ทดสอบ key") }
                        TextButton(onClick = { confirmDelete = true }) { Text("ลบ key", color = MaterialTheme.colorScheme.error) }
                    }
                }
                Hint("ขอ key ได้ที่ console.anthropic.com › API Keys · มีค่าใช้จ่ายตามการใช้งาน อ่านตาราง 1 รูปประมาณไม่กี่บาท")
                TextButton(
                    onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.anthropic.com/settings/keys"))) } },
                    contentPadding = PaddingValues(0.dp)
                ) { Text("เปิดหน้าขอ key ›") }
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.save(text) }, enabled = changed && text.isNotBlank()) { Text("บันทึก") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ปิด") } }
    )

    if (confirmDelete) {
        ConfirmDeleteDialog(
            title = "ลบ API key",
            message = "ต้องใส่ key ใหม่ก่อนใช้ AI อ่านตารางอีกครั้ง",
            confirmText = "ลบ",
            onConfirm = { confirmDelete = false; viewModel.delete(); text = "" },
            onDismiss = { confirmDelete = false }
        )
    }
}
