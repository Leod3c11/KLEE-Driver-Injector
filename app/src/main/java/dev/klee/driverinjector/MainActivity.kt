package dev.klee.driverinjector

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.klee.driverinjector.ui.components.FeedbackBanner
import dev.klee.driverinjector.ui.screens.AppsScreen
import dev.klee.driverinjector.ui.screens.DriversScreen
import dev.klee.driverinjector.ui.screens.LogsScreen
import dev.klee.driverinjector.ui.theme.DriverInjectorTheme
import dev.klee.driverinjector.ui.theme.InjectorColors
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        setContent {
            val vm: InjectorViewModel = viewModel()
            DriverInjectorTheme {
                DriverInjectorApp(vm, resumeTick.intValue)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}

private data class NavTab(val route: String, val label: String, val icon: ImageVector)

@Composable
private fun DriverInjectorApp(vm: InjectorViewModel, resumeTick: Int) {
    val systemStatus by vm.systemStatus.collectAsState()
    val forceNoRoot by vm.forceNoRootMode.collectAsState()
    val drivers by vm.drivers.collectAsState()
    val rules by vm.rules.collectAsState()
    val installedApps by vm.installedApps.collectAsState()
    val patchedPackages by vm.patchedPackages.collectAsState()
    val installedRulePackages by vm.installedRulePackages.collectAsState()
    val rootBackups by vm.rootBackupPackages.collectAsState()
    val noRootBundles by vm.noRootBundles.collectAsState()
    val externalPreview by vm.externalPreview.collectAsState()
    val externalBundle by vm.externalBundle.collectAsState()
    val appApis by vm.appGraphicsApis.collectAsState()
    val probeResult by vm.probeResult.collectAsState()
    val verification by vm.verification.collectAsState()
    val progressText by vm.progressText.collectAsState()
    val busy by vm.busy.collectAsState()
    val feedback by vm.feedback.collectAsState()
    val logs by vm.logs.collectAsState()
    val installEvent by vm.installEvents.collectAsState()

    var currentTab by remember { mutableStateOf("APPS") }

    val tabs = remember {
        listOf(
            NavTab("APPS", "Apps", Icons.Rounded.Apps),
            NavTab("DRIVERS", "Drivers", Icons.Rounded.FolderZip),
            NavTab("LOGS", "Logs", Icons.Rounded.Terminal)
        )
    }

    LaunchedEffect(installEvent?.id) {
        installEvent?.let { vm.onInstallEventHandled(it) }
    }

    LaunchedEffect(resumeTick) {
        if (resumeTick > 1) {
            vm.refreshOnResume()
        }
    }

    LaunchedEffect(feedback?.id) {
        val cur = feedback
        if (cur != null && !cur.isError) {
            delay(5500)
            if (vm.feedback.value?.id == cur.id) vm.dismissFeedback()
        }
    }

    Scaffold(
        containerColor = InjectorColors.Background,
        bottomBar = {
            NavigationBar(containerColor = InjectorColors.Surface, tonalElevation = 0.dp) {
                tabs.forEach { tab ->
                    val selected = currentTab == tab.route
                    NavigationBarItem(
                        selected = selected,
                        onClick = { currentTab = tab.route },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = InjectorColors.Primary,
                            selectedTextColor = InjectorColors.Primary,
                            indicatorColor = InjectorColors.Primary.copy(alpha = 0.16f),
                            unselectedIconColor = InjectorColors.TextMuted,
                            unselectedTextColor = InjectorColors.TextMuted
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (busy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = InjectorColors.Primary,
                    trackColor = InjectorColors.Surface
                )
            }

            AnimatedVisibility(visible = feedback != null, enter = fadeIn(), exit = fadeOut()) {
                feedback?.let { fb ->
                    FeedbackBanner(
                        feedback = fb,
                        onDismiss = vm::dismissFeedback,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (currentTab) {
                    "APPS" -> AppsScreen(
                        systemStatus = systemStatus,
                        forceNoRootMode = forceNoRoot,
                        rules = rules,
                        installedApps = installedApps,
                        drivers = drivers,
                        patchedPackages = patchedPackages,
                        installedRulePackages = installedRulePackages,
                        rootBackupPackages = rootBackups,
                        noRootBundles = noRootBundles,
                        externalPreview = externalPreview,
                        externalBundle = externalBundle,
                        appGraphicsApis = appApis,
                        lastVerification = verification,
                        progressText = progressText,
                        busy = busy,
                        onToggleForceNoRoot = vm::setForceNoRootMode,
                        onRecheckRoot = vm::recheckRoot,
                        onRequestShizuku = vm::requestShizukuPermission,
                        onLoadApps = vm::loadInstalledApps,
                        onDetectApi = vm::detectGraphicsApiForPackage,
                        onSaveRule = vm::saveRule,
                        onDeleteRule = vm::deleteRule,
                        onInjectRoot = vm::injectAppRoot,
                        onRestoreRoot = vm::restoreOriginalRoot,
                        onLaunchApp = vm::launchApp,
                        onVerifyNow = vm::verifyNow,
                        onBuildNoRootApk = vm::buildNoRootApk,
                        onInstallNoRootApk = vm::installNoRootBundle,
                        onUninstallOriginal = vm::requestUninstallOriginal,
                        onApplyAngleNow = vm::applyAngleNow,
                        onCopyAdbAngle = vm::copyAdbAngleCommand,
                        onInspectExternalArchive = vm::inspectExternalArchive,
                        onDismissExternalPreview = vm::dismissExternalPreview,
                        onPatchExternalArchive = vm::patchExternalArchive,
                        onInstallExternalBundle = vm::installExternalBundle,
                        onDismissExternalBundle = vm::dismissExternalBundle
                    )
                    "DRIVERS" -> DriversScreen(
                        drivers = drivers,
                        systemStatus = systemStatus,
                        probeResult = probeResult,
                        busy = busy,
                        onImportZip = vm::importDriverZip,
                        onProbeDriver = vm::probeDriver,
                        onDeleteDriver = vm::deleteDriver
                    )
                    "LOGS" -> LogsScreen(
                        logs = logs,
                        lastVerification = verification,
                        busy = busy,
                        onExportLog = vm::exportDiagnosticLog,
                        onClearLogs = vm::clearLogs
                    )
                }
            }
        }
    }
}
