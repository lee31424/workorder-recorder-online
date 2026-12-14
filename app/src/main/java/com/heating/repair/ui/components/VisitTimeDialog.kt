package com.heating.repair.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.heating.repair.util.VisitTime

/**
 * 上门时间选择器：先选「今天/明天/后天」，再选时分。
 * 结果换算成绝对时间戳保存。
 */
@Composable
fun VisitTimeDialog(
    initial: Long?,
    onDismiss: () -> Unit,
    onConfirm: (Long?) -> Unit
) {
    // 初始值：已有时间则沿用其 day/hour/minute（超出后天的按今天算）
    val initOffset = remember {
        if (initial == null) 0 else VisitTime.dayOffset(initial).coerceIn(0, 2)
    }
    var dayOffset by remember { mutableIntStateOf(initOffset) }
    var hour by remember { mutableIntStateOf(if (initial == null) 9 else VisitTime.hourOf(initial)) }
    var minute by remember {
        mutableIntStateOf(if (initial == null) 0 else (VisitTime.minuteOf(initial) / 5) * 5)
    }

    val options = listOf(
        0 to "今天",
        1 to "明天",
        2 to "后天"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("上门时间") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "先选日期，再选时分",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { (offset, label) ->
                        FilterChip(
                            selected = dayOffset == offset,
                            onClick = { dayOffset = offset },
                            label = { Text(label) }
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    HourMenu(hour = hour, onSelect = { hour = it })
                    Spacer(Modifier.width(8.dp))
                    Text("时", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.width(16.dp))
                    MinuteMenu(minute = minute, onSelect = { minute = it })
                    Spacer(Modifier.width(8.dp))
                    Text("分", style = MaterialTheme.typography.bodyLarge)
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    text = "预览：${VisitTime.label(VisitTime.resolve(dayOffset, hour, minute))}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(VisitTime.resolve(dayOffset, hour, minute))
            }) {
                Text("确定")
            }
        },
        dismissButton = {
            Row {
                if (initial != null) {
                    TextButton(onClick = { onConfirm(null) }) { Text("清除") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

@Composable
private fun HourMenu(hour: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text(String.format("%02d", hour))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            (0..23).forEach { value ->
                DropdownMenuItem(
                    text = { Text(String.format("%02d", value)) },
                    onClick = {
                        onSelect(value)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun MinuteMenu(minute: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text(String.format("%02d", minute))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            (0..55 step 5).forEach { value ->
                DropdownMenuItem(
                    text = { Text(String.format("%02d", value)) },
                    onClick = {
                        onSelect(value)
                        expanded = false
                    }
                )
            }
        }
    }
}
