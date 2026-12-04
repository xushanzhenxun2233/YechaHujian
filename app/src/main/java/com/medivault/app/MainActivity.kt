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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.layout.ContentScale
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

    companion object {
        private var sessionUnlocked = false

        @Volatile
        private var suppressLockUntilMillis = 0L

        /**
         * 启动扫码、拍照、相册、系统分享或文件选择器前调用，
         * 避免因临时切出到系统界面触发 onStop 而重复弹出生物识别锁。
         */
        fun suppressNextLockOnce() {
            suppressLockUntilMillis = System.currentTimeMillis() + 60_000L
        }
    }

    private var isUnlocked by mutableStateOf(true)
    private var authError by mutableStateOf<String?>(null)
    private var isAuthenticating = false
    private var pendingAutoAuth = false

    private fun triggerBiometricAuth() {
        authError = null
        if (!BiometricAuthHelper.canAuthenticate(this)) {
            sessionUnlocked = true
            isUnlocked = true
            pendingAutoAuth = false
            return
        }
        if (isAuthenticating) return
        isAuthenticating = true
        pendingAutoAuth = false
        BiometricAuthHelper.authenticate(
            activity = this,
            onSuccess = {
                isAuthenticating = false
                sessionUnlocked = true
                isUnlocked = true
            },
            onError = { msg ->
                isAuthenticating = false
                authError = msg
            }
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as MediVaultApp
        val lockEnabled = app.preferences.biometricLockEnabled.value
        isUnlocked = !lockEnabled || (savedInstanceState != null && sessionUnlocked)
        if (isUnlocked) {
            sessionUnlocked = true
            pendingAutoAuth = false
        } else {
            pendingAutoAuth = true
        }

        setContent {
            val themeMode by app.preferences.themeMode.collectAsState()
            val dynamicColorEnabled by app.preferences.dynamicColorEnabled.collectAsState()

            MediVaultTheme(
                themeMode = themeMode,
                dynamicColor = dynamicColorEnabled
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    val vm: MediVaultViewModel = viewModel(
                        factory = MediVaultViewModel.Factory(
                            appContext = applicationContext,
                            repository = app.repository,
                            locationResolver = app.locationResolver,
                            preferences = app.preferences
                        )
                    )
                    MediVaultRoot(
                        viewModel = vm,
                        onLockNow = {
                            sessionUnlocked = false
                            isUnlocked = false
                            pendingAutoAuth = false
                            triggerBiometricAuth()
                        }
                    )

                    if (!isUnlocked) {
                        BiometricLockOverlay(
                            errorMessage = authError,
                            onUnlockClick = { triggerBiometricAuth() }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 回到前台后清除临时免锁标记，保证下次真正切后台仍会正常上锁
        if (isUnlocked) {
            suppressLockUntilMillis = 0L
        }
        if (!isUnlocked && pendingAutoAuth && !isAuthenticating && hasWindowFocus()) {
            window.decorView.post {
                if (!isUnlocked && pendingAutoAuth && !isAuthenticating && hasWindowFocus()) {
                    triggerBiometricAuth()
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isUnlocked && pendingAutoAuth && !isAuthenticating) {
            window.decorView.post {
                if (!isUnlocked && pendingAutoAuth && !isAuthenticating && hasWindowFocus()) {
                    triggerBiometricAuth()
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val app = application as MediVaultApp
        if (!isChangingConfigurations) {
            val suppressed = System.currentTimeMillis() < suppressLockUntilMillis
            if (suppressed) {
                // 放行本次内部跳转（扫码/拍照/选图/分享），不锁定
                return
            }
            if (!isAuthenticating && app.preferences.biometricLockEnabled.value) {
                sessionUnlocked = false
                isUnlocked = false
                pendingAutoAuth = true
                authError = null
            }
        }
    }
}

@Composable
private fun BiometricLockOverlay(
    errorMessage: String?,
    onUnlockClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .clickable(interactionSource = interactionSource, indication = null) { }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_launcher_foreground_img),
                contentDescription = "夜叉护笺",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(92.dp)
                    .clip(RoundedCornerShape(22.dp))
            )
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "夜叉护笺",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "已开启生物识别保护，请验证身份",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(28.dp))
            Button(
                onClick = onUnlockClick,
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Default.Fingerprint, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("指纹 / 人脸解锁")
            }
            if (!errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

private data class NavTab(
    val label: String,
    val icon: ImageVector
)

@Composable
private fun MediVaultRoot(
    viewModel: MediVaultViewModel,
    onLockNow: () -> Unit
) {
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
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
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
                3 -> SettingsBackupScreen(viewModel, onLockNow = onLockNow)
            }
        }
    }
}
