package dev.klee.driverinjector

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.klee.driverinjector.i18n.AppLanguage
import dev.klee.driverinjector.i18n.AppStringsCatalog
import dev.klee.driverinjector.i18n.LanguagePickerDialog
import dev.klee.driverinjector.i18n.LocalAppStrings
import dev.klee.driverinjector.ui.components.FeedbackBanner
import dev.klee.driverinjector.ui.screens.AppsScreen
import dev.klee.driverinjector.ui.screens.DriversScreen
import dev.klee.driverinjector.ui.screens.LogsScreen
import dev.klee.driverinjector.ui.screens.PanvkForgeScreen
import dev.klee.driverinjector.ui.screens.WrapperLabScreen
import dev.klee.driverinjector.ui.theme.DriverInjectorTheme
import dev.klee.driverinjector.ui.theme.InjectorColors
import kotlinx.coroutines.delay
import java.util.Locale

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
        InstallResultReceiver.isMainActivityForeground.set(true)
        resumeTick.intValue++
    }

    override fun onPause() {
        super.onPause()
        InstallResultReceiver.isMainActivityForeground.set(false)
    }
}

private data class NavTab(val route: String, val label: String, val icon: ImageVector)

@Composable
private fun DriverInjectorApp(vm: InjectorViewModel, resumeTick: Int) {
    val activityContext = LocalContext.current
    val configuration = LocalConfiguration.current
    val systemLocale: Locale = remember(configuration) {
        if (!configuration.locales.isEmpty) configuration.locales[0] else Locale.getDefault()
    }
    val selectedLanguageCode by vm.languageCode.collectAsState()
    val resolvedLanguage = remember(selectedLanguageCode, systemLocale) {
        AppStringsCatalog.resolveLanguage(selectedLanguageCode, systemLocale)
    }
    val appStrings = remember(resolvedLanguage, systemLocale) {
        AppStringsCatalog.forLanguage(resolvedLanguage, systemLocale)
    }
    val layoutDir = if (resolvedLanguage.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    var showLanguagePicker by remember { mutableStateOf(false) }

    val systemStatus by vm.systemStatus.collectAsState()
    val forceNoRoot by vm.forceNoRootMode.collectAsState()
    val drivers by vm.drivers.collectAsState()
    val rules by vm.rules.collectAsState()
    val installedApps by vm.installedApps.collectAsState()
    val patchedPackages by vm.patchedPackages.collectAsState()
    val installedRulePackages by vm.installedRulePackages.collectAsState()
    val installedEmbeddedStatus by vm.installedEmbeddedStatus.collectAsState()
    val rootBackups by vm.rootBackupPackages.collectAsState()
    val gameDataVaults by vm.gameDataVaults.collectAsState()
    val noRootBundles by vm.noRootBundles.collectAsState()
    val externalPreview by vm.externalPreview.collectAsState()
    val externalBundle by vm.externalBundle.collectAsState()
    val appApis by vm.appGraphicsApis.collectAsState()
    val probeResult by vm.probeResult.collectAsState()
    val stockVulkanProfile by vm.stockVulkanProfile.collectAsState()
    val lastWrapperResult by vm.lastWrapperResult.collectAsState()
    val panvkTelemetry by vm.panvkTelemetry.collectAsState()
    val panvkCloudConfig by vm.panvkCloudConfig.collectAsState()
    val panvkCloudRuns by vm.panvkCloudRuns.collectAsState()
    val panvkOwnReleases by vm.panvkOwnReleases.collectAsState()
    val panvkCommunityReleases by vm.panvkCommunityReleases.collectAsState()
    val lastImportedPanvk by vm.lastImportedPanvk.collectAsState()
    val terminalState by vm.terminalState.collectAsState()
    val verification by vm.verification.collectAsState()
    val progressText by vm.progressText.collectAsState()
    val busy by vm.busy.collectAsState()
    val feedback by vm.feedback.collectAsState()
    val logs by vm.logs.collectAsState()
    val installEvent by vm.installEvents.collectAsState()
    val pendingConfirm by InstallResultReceiver.pendingConfirm.collectAsState()

    var currentTab by remember { mutableStateOf("APPS") }

    val tabs = remember(appStrings) {
        listOf(
            NavTab("APPS", appStrings.navApps, Icons.Rounded.Apps),
            NavTab("DRIVERS", appStrings.navDrivers, Icons.Rounded.FolderZip),
            NavTab("PANVK", appStrings.navPanvk, Icons.Rounded.LocalFireDepartment),
            NavTab("WRAPPER", appStrings.navWrapper, Icons.Rounded.AutoAwesome),
            NavTab("LOGS", appStrings.navLogs, Icons.Rounded.Terminal)
        )
    }

    val effectiveRoot = systemStatus.hasRoot && !forceNoRoot
    val ambientAccent = when {
        currentTab == "PANVK" -> InjectorColors.Panvk
        currentTab == "WRAPPER" -> InjectorColors.Vulkan
        effectiveRoot -> InjectorColors.Success
        else -> InjectorColors.Vulkan
    }

    LaunchedEffect(pendingConfirm?.id) {
        val pending = pendingConfirm ?: return@LaunchedEffect
        InstallResultReceiver.clearPendingConfirm()
        runCatching {
            activityContext.startActivity(pending.intent)
        }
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
            delay(6500)
            if (vm.feedback.value?.id == cur.id) vm.dismissFeedback()
        }
    }

    CompositionLocalProvider(
        LocalAppStrings provides appStrings,
        LocalLayoutDirection provides layoutDir
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(InjectorColors.Background)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                ambientAccent.copy(alpha = 0.12f),
                                InjectorColors.Primary.copy(alpha = 0.04f),
                                Color.Transparent
                            )
                        )
                    )
            )

            Scaffold(
                containerColor = Color.Transparent,
                bottomBar = {
                    FloatingPillBottomBar(
                        tabs = tabs,
                        currentRoute = currentTab,
                        onSelect = { currentTab = it }
                    )
                }
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (busy) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.5.dp),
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
                        AnimatedContent(
                            targetState = currentTab,
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            label = "tabTransition"
                        ) { tabRoute ->
                            when (tabRoute) {
                                "APPS" -> AppsScreen(
                                    systemStatus = systemStatus,
                                    forceNoRootMode = forceNoRoot,
                                    rules = rules,
                                    installedApps = installedApps,
                                    drivers = drivers,
                                    patchedPackages = patchedPackages,
                                    installedRulePackages = installedRulePackages,
                                    installedEmbeddedStatus = installedEmbeddedStatus,
                                    rootBackupPackages = rootBackups,
                                    gameDataVaults = gameDataVaults,
                                    noRootBundles = noRootBundles,
                                    externalPreview = externalPreview,
                                    externalBundle = externalBundle,
                                    appGraphicsApis = appApis,
                                    lastVerification = verification,
                                    progressText = progressText,
                                    busy = busy,
                                    activeLanguageBadge = "${resolvedLanguage.flag} ${resolvedLanguage.shortBadge}",
                                    onOpenLanguagePicker = { showLanguagePicker = true },
                                    onToggleForceNoRoot = vm::setForceNoRootMode,
                                    onRecheckRoot = vm::recheckRoot,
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
                                    onBackupGameData = vm::backupGameDataNow,
                                    onRestoreGameData = vm::restoreGameDataNow,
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
                                    onSaveToDownloads = vm::saveDriverToDownloads,
                                    onDeleteDriver = vm::deleteDriver
                                )
                                "PANVK" -> PanvkForgeScreen(
                                    telemetry = panvkTelemetry,
                                    hasRoot = systemStatus.hasRoot,
                                    cloudConfig = panvkCloudConfig,
                                    cloudRuns = panvkCloudRuns,
                                    ownForgeReleases = panvkOwnReleases,
                                    communityReleases = panvkCommunityReleases,
                                    lastImportedPanvk = lastImportedPanvk,
                                    terminalState = terminalState,
                                    progressText = progressText,
                                    busy = busy,
                                    onSaveCloudConfig = vm::savePanvkCloudConfig,
                                    onDispatchCloudBuild = vm::dispatchPanvkCloudBuild,
                                    onRefreshCloudRuns = vm::refreshPanvkCloudRuns,
                                    onRefreshCommunityHub = vm::refreshPanvkCommunityHub,
                                    onDownloadAndImportRelease = vm::downloadAndImportPanvkRelease,
                                    onSaveLocalScript = vm::savePanvkLocalScript,
                                    onCopyLocalScript = vm::copyPanvkLocalScript,
                                    onApplyRuntimeTuningToPanvkApps = vm::applyPanvkRuntimeTuningToApps,
                                    onProbeDriver = vm::probeDriver,
                                    onSetTerminalUseRoot = vm::setTerminalUseRoot,
                                    onRunTerminalCommand = vm::runTerminalCommand,
                                    onRunTerminalAudit = vm::runTerminalAudit,
                                    onRunTerminalAutoSetup = vm::runTerminalAutoSetup,
                                    onRunTerminalBuildPanvk = vm::runTerminalBuildPanvk,
                                    onStopTerminalProcess = vm::stopTerminalProcess,
                                    onClearTerminal = vm::clearTerminal,
                                    onCopyTerminalOutput = vm::copyTerminalOutput,
                                    onExportCompileLog = vm::exportPanvkCompileLog,
                                    onImportBuiltZip = vm::importZipFileFromTerminal,
                                    onSaveBuiltZipToDownloads = vm::saveBuiltZipToDownloads,
                                    onSaveDriverToDownloads = vm::saveDriverToDownloads
                                )
                                "WRAPPER" -> WrapperLabScreen(
                                    stockProfile = stockVulkanProfile,
                                    drivers = drivers,
                                    lastWrapperResult = lastWrapperResult,
                                    probeResult = probeResult,
                                    progressText = progressText,
                                    busy = busy,
                                    onInspectStock = vm::inspectStockVulkan,
                                    onBuildWrapper = vm::buildVulkanWrapper,
                                    onProbeDriver = vm::probeDriver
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

            if (showLanguagePicker) {
                LanguagePickerDialog(
                    selectedCode = selectedLanguageCode,
                    systemLocale = systemLocale,
                    onSelect = vm::setLanguageCode,
                    onDismiss = { showLanguagePicker = false }
                )
            }
        }
    }
}

@Composable
private fun FloatingPillBottomBar(
    tabs: List<NavTab>,
    currentRoute: String,
    onSelect: (String) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(InjectorColors.Surface.copy(alpha = 0.96f))
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            InjectorColors.Border.copy(alpha = 0.9f),
                            InjectorColors.BorderSubtle.copy(alpha = 0.5f)
                        )
                    ),
                    shape = RoundedCornerShape(24.dp)
                )
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEach { tab ->
                val selected = currentRoute == tab.route
                val isPanvk = tab.route == "PANVK"
                val accentColor = if (isPanvk) InjectorColors.Panvk else InjectorColors.Primary
                val activeBrush = if (isPanvk) {
                    Brush.horizontalGradient(
                        listOf(
                            InjectorColors.Panvk.copy(alpha = 0.25f),
                            InjectorColors.Warning.copy(alpha = 0.22f)
                        )
                    )
                } else {
                    Brush.horizontalGradient(
                        listOf(
                            InjectorColors.Primary.copy(alpha = 0.22f),
                            InjectorColors.Vulkan.copy(alpha = 0.22f)
                        )
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .then(
                            if (selected) {
                                Modifier
                                    .background(activeBrush)
                                    .border(1.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                            } else {
                                Modifier
                            }
                        )
                        .clickable { onSelect(tab.route) }
                        .padding(vertical = 8.dp, horizontal = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = if (selected) accentColor else InjectorColors.TextMuted,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = tab.label,
                        color = if (selected) InjectorColors.TextPrimary else InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
