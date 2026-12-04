package com.medivault.app.notification

import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.medivault.app.MediVaultApp
import com.medivault.app.data.db.MedicationCheckInEntity
import com.medivault.app.ui.theme.MediVaultTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 到点服药弹窗提醒界面：支持亮屏/锁屏弹出，点击「已服药 · 立即打卡」直接完成一次打卡。
 */
class ReminderPopupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val medId = intent.getLongExtra(MedicationNotificationHelper.EXTRA_MED_ID, -1L)
        val medName = intent.getStringExtra(MedicationNotificationHelper.EXTRA_MED_NAME) ?: "按时服药"
        val medDosage = intent.getStringExtra(MedicationNotificationHelper.EXTRA_MED_DOSAGE) ?: ""
        val scheduleTime = intent.getStringExtra(MedicationNotificationHelper.EXTRA_SCHEDULE_TIME) ?: ""
        val notificationId = intent.getIntExtra(MedicationNotificationHelper.EXTRA_NOTIFICATION_ID, -1)

        val app = application as MediVaultApp

        setContent {
            val themeMode by app.preferences.themeMode.collectAsState()
            val dynamicColor by app.preferences.dynamicColorEnabled.collectAsState()
            val scope = rememberCoroutineScope()

            MediVaultTheme(themeMode = themeMode, dynamicColor = dynamicColor) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.Alarm,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(36.dp)
                                    )
                                }

                                Text(
                                    text = "到点服药提醒",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )

                                Text(
                                    text = medName,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold
                                )

                                Text(
                                    text = buildString {
                                        if (scheduleTime.isNotBlank()) append("提醒时间：$scheduleTime")
                                        if (medDosage.isNotBlank()) {
                                            if (isNotEmpty()) append("  ·  ")
                                            append("剂量：$medDosage")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                Button(
                                    onClick = {
                                        scope.launch {
                                            val message = withContext(Dispatchers.IO) {
                                                val db = app.database
                                                val med = db.medicationDao().getByIdSync(medId)
                                                val todayKey = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                                                var msg = "「$medName」今日剂量已全部完成"
                                                if (med != null) {
                                                    val existing = db.medicationCheckInDao()
                                                        .getForMedicationOnDate(med.id, todayKey)
                                                    val taken = existing.map { it.doseIndex }.toSet()
                                                    val nextDose = (1..med.timesPerDay).firstOrNull { it !in taken }
                                                    if (nextDose != null) {
                                                        db.medicationCheckInDao().insert(
                                                            MedicationCheckInEntity(
                                                                medicationId = med.id,
                                                                dateKey = todayKey,
                                                                doseIndex = nextDose
                                                            )
                                                        )
                                                        msg = "已打卡：${med.name}（第 $nextDose/${med.timesPerDay} 次）"
                                                    }
                                                }
                                                if (notificationId > 0) {
                                                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                                                    nm.cancel(notificationId)
                                                }
                                                MedicationNotificationHelper.updateLiveMedicationActivity(this@ReminderPopupActivity)
                                                msg
                                            }
                                            Toast.makeText(this@ReminderPopupActivity, message, Toast.LENGTH_SHORT).show()
                                            finish()
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("已服药 · 立即打卡 (+1次)", fontWeight = FontWeight.Bold)
                                }

                                OutlinedButton(
                                    onClick = { finish() },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Text("稍后再说")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
