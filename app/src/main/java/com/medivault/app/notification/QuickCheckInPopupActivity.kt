package com.medivault.app.notification

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.medivault.app.MainActivity
import com.medivault.app.MediVaultApp
import com.medivault.app.ui.theme.MediVaultTheme
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 点击实时活动通知或「全部打卡」按钮时弹出的快捷展开选项卡：
 * 一次性列出今日所有在服药品，支持逐次点击打卡并实时同步通知栏进度。
 */
class QuickCheckInPopupActivity : ComponentActivity() {
    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as MediVaultApp
        val todayKey = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

        setContent {
            val themeMode by app.preferences.themeMode.collectAsState()
            val dynamicColor by app.preferences.dynamicColorEnabled.collectAsState()
            val medications by app.repository.medications.collectAsState(initial = emptyList())
            val todayCheckIns by app.repository.observeCheckInsForDate(todayKey).collectAsState(initial = emptyList())
            val scope = rememberCoroutineScope()

            val activeMeds = remember(medications) { medications.filter { it.isActive } }
            val totalTarget = remember(activeMeds) { activeMeds.sumOf { it.timesPerDay } }
            val completed = remember(activeMeds, todayCheckIns) {
                val activeIds = activeMeds.map { it.id }.toSet()
                todayCheckIns.count { it.medicationId in activeIds }
            }
            val progress = if (totalTarget > 0) (completed.toFloat() / totalTarget).coerceIn(0f, 1f) else 0f

            MediVaultTheme(themeMode = themeMode, dynamicColor = dynamicColor) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.Medication,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            Text(
                                                text = "今日服药快捷打卡",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = "$todayKey · 已完成 $completed / $totalTarget 次",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    IconButton(onClick = { finish() }) {
                                        Icon(Icons.Default.Close, contentDescription = "关闭")
                                    }
                                }

                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )

                                if (activeMeds.isEmpty()) {
                                    Text(
                                        text = "暂无在服药品",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 16.dp)
                                    )
                                } else {
                                    LazyColumn(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 420.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        items(activeMeds, key = { it.id }) { med ->
                                            val takenSet = remember(todayCheckIns, med.id) {
                                                todayCheckIns
                                                    .filter { it.medicationId == med.id }
                                                    .map { it.doseIndex }
                                                    .toSet()
                                            }
                                            val allDone = takenSet.size >= med.timesPerDay

                                            Surface(
                                                shape = RoundedCornerShape(14.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Column(
                                                    modifier = Modifier.padding(12.dp),
                                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Text(
                                                                text = med.name,
                                                                style = MaterialTheme.typography.titleSmall,
                                                                fontWeight = FontWeight.Bold
                                                            )
                                                            Text(
                                                                text = "${med.dosageText} · ${takenSet.size}/${med.timesPerDay} 次",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                                            )
                                                        }
                                                        TextButton(
                                                            enabled = !allDone,
                                                            onClick = {
                                                                scope.launch {
                                                                    app.repository.quickCheckInNextDose(med, todayKey)
                                                                    MedicationNotificationHelper.updateLiveMedicationActivity(this@QuickCheckInPopupActivity)
                                                                }
                                                            }
                                                        ) {
                                                            Icon(
                                                                Icons.Default.CheckCircle,
                                                                contentDescription = null,
                                                                modifier = Modifier.size(16.dp)
                                                            )
                                                            Spacer(modifier = Modifier.width(4.dp))
                                                            Text(if (allDone) "已完成" else "+1打卡")
                                                        }
                                                    }

                                                    FlowRow(
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        for (idx in 1..med.timesPerDay) {
                                                            val checked = idx in takenSet
                                                            FilterChip(
                                                                selected = checked,
                                                                onClick = {
                                                                    scope.launch {
                                                                        app.repository.toggleDoseCheckIn(med.id, todayKey, idx)
                                                                        MedicationNotificationHelper.updateLiveMedicationActivity(this@QuickCheckInPopupActivity)
                                                                    }
                                                                },
                                                                label = { Text("第${idx}次") },
                                                                leadingIcon = if (checked) {
                                                                    {
                                                                        Icon(
                                                                            Icons.Default.Check,
                                                                            contentDescription = null,
                                                                            modifier = Modifier.size(14.dp)
                                                                        )
                                                                    }
                                                                } else null,
                                                                colors = FilterChipDefaults.filterChipColors(
                                                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                                                    selectedLabelColor = Color.White,
                                                                    selectedLeadingIconColor = Color.White
                                                                )
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                HorizontalDivider()

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            startActivity(
                                                Intent(this@QuickCheckInPopupActivity, MainActivity::class.java).apply {
                                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                                                }
                                            )
                                            finish()
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Text("打开夜叉护笺")
                                    }
                                    Button(
                                        onClick = { finish() },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Text("完成")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
