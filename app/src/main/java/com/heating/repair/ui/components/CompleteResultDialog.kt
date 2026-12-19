package com.heating.repair.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.heating.repair.model.VisitResult

/**
 * 完成工单时的「处理结果」选择弹窗。
 * 必须选择一项才能确认；选「自定义」时必须填写文字。
 */
@Composable
fun CompleteResultDialog(
    ticketTitle: String,
    initialResult: VisitResult? = null,
    initialNote: String = "",
    onDismiss: () -> Unit,
    onConfirm: (VisitResult, String) -> Unit
) {
    var selected by remember { mutableStateOf(initialResult) }
    var customText by remember {
        mutableStateOf(if (initialResult == VisitResult.CUSTOM) initialNote else "")
    }

    val canConfirm = when (selected) {
        null -> false
        VisitResult.CUSTOM -> customText.isNotBlank()
        else -> true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("处理结果") },
        text = {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .selectableGroup()
            ) {
                Text(
                    text = ticketTitle.ifBlank { "该工单" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))

                VisitResult.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = selected == option,
                                onClick = { selected = option },
                                role = Role.RadioButton
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        RadioButton(
                            selected = selected == option,
                            onClick = null
                        )
                        Text(option.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }

                if (selected == VisitResult.CUSTOM) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = customText,
                        onValueChange = { customText = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 72.dp, max = 140.dp),
                        placeholder = { Text("填写处理情况，如：已更换滤网并冲洗管道") },
                        label = { Text("自定义结果") }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canConfirm,
                onClick = {
                    val result = selected ?: return@TextButton
                    onConfirm(result, customText)
                }
            ) {
                Text("确定完成")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
