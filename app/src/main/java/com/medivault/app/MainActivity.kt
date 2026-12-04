package com.medivault.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.medivault.app.ui.screens.InsuranceScreen
import com.medivault.app.ui.screens.MedicationsScreen
import com.medivault.app.ui.screens.RecordsScreen
import com.medivault.app.ui.screens.SettingsBackupScreen
import com.medivault.app.ui.theme.MediVaultTheme
import com.medivault.app.ui.viewmodel.MediVaultViewModel
import com.medivault.app.util.BiometricAuthHelper

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as MediVaultApp
        setContent {
            val themeMode by app.preferences.themeMode.collectAsState()
            val lockEnabled by app.preferences.biometricLockEnabled.collectAsState()
            var isUnlocked by rememberSaveable { mutableStateOf(!lockEnabled) }
            var authMessage by remember { mutableStateOf("请验证指纹、面容或锁屏密码进入夜叉护笺") }

            val triggerAuth = {
                BiometricAuthHelper.authenticate(
                    activity = this@MainActivity,
                    onSuccess = { isUnlocked = true },
                    onError = { err -> authMessage = err }
                )
            }

            // 进入 App 自动弹出系统生物识别认证
            LaunchedEffect(lockEnabled) {
                if (!lockEnabled) {
                    isUnlocked = true
                } else if (!isUnlocked) {
                    triggerAuth()
                }
            }

            MediVaultTheme(themeMode = themeMode) {
                if (lockEnabled && !isUnlocked) {
                    BiometricLockScreen(
                        message = authMessage,
                        onRetryAuth = triggerAuth
                    )
                } else {
                    val vm: MediVaultViewModel = viewModel(
                        factory = MediVaultViewModel.Factory(
                            appContext = applicationContext,
                            repository = app.repository,
                            locationResolver = app.locationResolver,
                            preferences = app.preferences
                        )
                    )
                    MediVaultRoot(viewModel = vm)
                }
            }
        }
    }
}

@Composable
private fun BiometricLockScreen(
    message: String,
    onRetryAuth: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_launcher_foreground_img),
                contentDescription = "夜叉护笺",
                modifier = Modifier
                    .size(104.dp)
                    .clip(RoundedCornerShape(24.dp))
            )
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "夜叉护笺",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(28.dp))
            Button(
                onClick = onRetryAuth,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth(0.75f)
                    .height(50.dp)
            ) {
                Icon(Icons.Default.Fingerprint, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("验证生物识别解锁", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private data class NavTab(
    val label: String,
    val icon: ImageVector
)

@Composable
private fun MediVaultRoot(viewModel: MediVaultViewModel) {
    // 默认第一个标签页为「开药打卡」
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    // Android 13+ 请求通知权限，保障到点吃药提醒与实时进度通知正常展示
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.refreshLiveActivityNotification()
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                viewModel.appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.refreshLiveActivityNotification()
            }
        } else {
            viewModel.refreshLiveActivityNotification()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val tabs = remember {
        listOf(
            NavTab("开药打卡", Icons.Default.Medication),
            NavTab("病例相册", Icons.Default.PhotoLibrary),
            NavTab("医保计算", Icons.Default.Calculate),
            NavTab("设置迁移", Icons.Default.FolderZip)
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
        ) {
            when (selectedTab) {
                0 -> MedicationsScreen(viewModel)
                1 -> RecordsScreen(viewModel)
                2 -> InsuranceScreen(viewModel)
                3 -> SettingsBackupScreen(viewModel)
            }
        }
    }
}
