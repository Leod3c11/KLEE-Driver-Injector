package dev.klee.driverinjector

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.klee.driverinjector.patcher.ApkPatcherEngine
import dev.klee.driverinjector.patcher.OriginalSignatureInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class UiFeedback(
    val id: Long = System.currentTimeMillis(),
    val text: String,
    val isError: Boolean = false
)

class InjectorViewModel(application: Application) : AndroidViewModel(application) {

    private val shell = RootShell()
    private val driverStore = VulkanDriverStore(application.applicationContext)
    private val settingsStore = InjectorSettingsStore(application.applicationContext)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var verifyJob: Job? = null

    private val _systemStatus = MutableStateFlow(DeviceSystemStatus())
    val systemStatus = _systemStatus.asStateFlow()

    private val _forceNoRootMode = MutableStateFlow(settingsStore.loadForceNoRootMode())
    val forceNoRootMode = _forceNoRootMode.asStateFlow()

    private val _languageCode = MutableStateFlow(settingsStore.loadLanguageCode())
    val languageCode = _languageCode.asStateFlow()

    private val _drivers = MutableStateFlow<List<VulkanDriverPackage>>(driverStore.loadDrivers())
    val drivers = _drivers.asStateFlow()

    private val _rules = MutableStateFlow<List<AppDriverRule>>(settingsStore.loadRules())
    val rules = _rules.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppEntry>>(emptyList())
    val installedApps = _installedApps.asStateFlow()

    private val _patchedPackages = MutableStateFlow<Set<String>>(emptySet())
    val patchedPackages = _patchedPackages.asStateFlow()

    private val _installedRulePackages = MutableStateFlow<Set<String>>(emptySet())
    val installedRulePackages = _installedRulePackages.asStateFlow()

    private val _installedEmbeddedStatus = MutableStateFlow<Map<String, ApkPatcherEngine.InstalledEmbeddedStatus>>(emptyMap())
    val installedEmbeddedStatus = _installedEmbeddedStatus.asStateFlow()

    private val _rootBackupPackages = MutableStateFlow<Set<String>>(emptySet())
    val rootBackupPackages = _rootBackupPackages.asStateFlow()

    private val _gameDataVaults = MutableStateFlow<Map<String, GameDataVaultStatus>>(emptyMap())
    val gameDataVaults = _gameDataVaults.asStateFlow()

    private val _noRootBundles = MutableStateFlow<Map<String, NoRootPatchedBundle>>(emptyMap())
    val noRootBundles = _noRootBundles.asStateFlow()

    private val _externalPreview = MutableStateFlow<ExternalArchivePreview?>(null)
    val externalPreview = _externalPreview.asStateFlow()

    private val _externalBundle = MutableStateFlow<NoRootPatchedBundle?>(null)
    val externalBundle = _externalBundle.asStateFlow()

    private val _appGraphicsApis = MutableStateFlow<Map<String, AppGraphicsApiInfo>>(emptyMap())
    val appGraphicsApis = _appGraphicsApis.asStateFlow()

    private val _probeResult = MutableStateFlow<AdrenoToolsProbeResult?>(null)
    val probeResult = _probeResult.asStateFlow()

    private val _stockVulkanProfile = MutableStateFlow<StockVulkanProfile?>(null)
    val stockVulkanProfile = _stockVulkanProfile.asStateFlow()

    private val _lastWrapperResult = MutableStateFlow<WrapperBuildResult?>(null)
    val lastWrapperResult = _lastWrapperResult.asStateFlow()

    private val _panvkTelemetry = MutableStateFlow(PanvkForgeEngine.inspectHardware(null))
    val panvkTelemetry = _panvkTelemetry.asStateFlow()

    private val _panvkCloudConfig = MutableStateFlow(PanvkForgePrefs.load(application.applicationContext))
    val panvkCloudConfig = _panvkCloudConfig.asStateFlow()

    private val _panvkCloudRuns = MutableStateFlow<List<PanvkCloudRun>>(emptyList())
    val panvkCloudRuns = _panvkCloudRuns.asStateFlow()

    private val _panvkOwnReleases = MutableStateFlow<List<PanvkReleasePackage>>(emptyList())
    val panvkOwnReleases = _panvkOwnReleases.asStateFlow()

    private val _panvkCommunityReleases = MutableStateFlow<List<PanvkReleasePackage>>(emptyList())
    val panvkCommunityReleases = _panvkCommunityReleases.asStateFlow()

    private val _lastImportedPanvk = MutableStateFlow<VulkanDriverPackage?>(null)
    val lastImportedPanvk = _lastImportedPanvk.asStateFlow()

    private val embeddedTerminal = PanvkEmbeddedTerminal(application.applicationContext, viewModelScope)
    val terminalState = embeddedTerminal.state

    private val _verification = MutableStateFlow<VulkanVerificationResult?>(null)
    val verification = _verification.asStateFlow()

    private val _progressText = MutableStateFlow<String?>(null)
    val progressText = _progressText.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    private val _feedback = MutableStateFlow<UiFeedback?>(null)
    val feedback = _feedback.asStateFlow()

    private val _logs = MutableStateFlow<List<ActionLogEntry>>(emptyList())
    val logs = _logs.asStateFlow()

    val installEvents = InstallResultReceiver.events

    init {
        refreshAll()
    }

    override fun onCleared() {
        super.onCleared()
        embeddedTerminal.stopActiveProcess()
        _externalPreview.value?.stageDir?.deleteRecursively()
    }

    fun isEffectiveRootMode(): Boolean = _systemStatus.value.hasRoot && !_forceNoRootMode.value

    fun setForceNoRootMode(forceNoRoot: Boolean) {
        settingsStore.saveForceNoRootMode(forceNoRoot)
        _forceNoRootMode.value = forceNoRoot
        embeddedTerminal.syncEnvironmentHints(isEffectiveRootMode())
        showInfo(
            if (forceNoRoot) "Modo Sem Root ativado (gera APK com driver embutido e compila PanVK via PRoot)."
            else if (_systemStatus.value.hasRoot) "Modo Root automático ativado (1-toque & troca instantânea)."
            else "Dispositivo sem Root detectado — usando Modo Sem Root."
        )
    }

    fun setLanguageCode(code: String) {
        settingsStore.saveLanguageCode(code)
        _languageCode.value = code
    }

    fun dismissFeedback() {
        _feedback.value = null
    }

    fun showInfo(msg: String) {
        _feedback.value = UiFeedback(text = msg, isError = false)
    }

    fun onInstallEventHandled(ev: InstallCallbackEvent) {
        InstallResultReceiver.clearEvent()
        val actionLabel = if (ev.isUninstall) "Desinstalar Original (${ev.packageName})" else "Instalar APK (${ev.packageName})"
        recordLog(actionLabel, ev.message, !ev.success)
        _feedback.value = UiFeedback(text = ev.message, isError = !ev.success)
        if (!ev.isUninstall && ev.success && ev.packageName.isNotBlank()) {
            autoRestoreVaultIfPresent(ev.packageName)
        } else {
            refreshPatchedStates()
        }
    }

    fun recheckRoot() = runTask {
        val ctx = getApplication<Application>().applicationContext
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
        _systemStatus.value = status
        refreshPatchedStatesInternal(ctx)
        val msg = if (status.hasRoot) {
            "Root detectado! ${status.rootDetail}"
        } else {
            "Root não detectado. Conceda Root no KernelSU/Magisk ou continue no Modo Sem Root."
        }
        recordLog("Revalidar Root", msg, !status.hasRoot)
        _feedback.value = UiFeedback(text = msg, isError = !status.hasRoot)
    }

    fun refreshOnResume() = runQuietTask {
        val ctx = getApplication<Application>().applicationContext
        val prev = _systemStatus.value
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
        _systemStatus.value = status
        if (!prev.hasRoot && status.hasRoot) {
            recordLog("Detectar Root", "Root concedido: ${status.rootDetail}", false)
            showInfo("Root detectado! Modo 1-toque ativado.")
        }
        refreshPatchedStatesInternal(ctx)
        // If user installed a patched APK via system installer, automatically restore any parked vault data!
        val installedNow = _installedRulePackages.value
        val parked = _gameDataVaults.value.keys.filter { installedNow.contains(it) }
        for (pkg in parked) {
            autoRestoreVaultIfPresent(pkg)
        }
    }

    fun refreshAll() = runQuietTask {
        val ctx = getApplication<Application>().applicationContext
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
        _systemStatus.value = status
        embeddedTerminal.syncEnvironmentHints(isEffectiveRootMode())
        _drivers.value = driverStore.loadDrivers()
        refreshPatchedStatesInternal(ctx)
        detectGraphicsApisForRulesInternal(ctx)
        if (_stockVulkanProfile.value == null) {
            val stock = withContext(Dispatchers.IO) { StockVulkanInspector.inspect() }
            _stockVulkanProfile.value = stock
            _panvkTelemetry.value = PanvkForgeEngine.inspectHardware(stock)
        }
    }

    fun refreshPatchedStates() = runQuietTask {
        refreshPatchedStatesInternal(getApplication<Application>().applicationContext)
    }

    private suspend fun refreshPatchedStatesInternal(ctx: Context) {
        val pkgs = (_rules.value.map { it.packageName } + _noRootBundles.value.keys + listOfNotNull(_externalBundle.value?.packageName)).distinct()
        val hasRoot = isEffectiveRootMode() && shell.rootCheck()
        val (installed, patched, embedded) = withContext(Dispatchers.IO) {
            Triple(
                DriverInjectorEngine.detectInstalledPackages(ctx, pkgs),
                DriverInjectorEngine.detectPatchedPackages(ctx, pkgs, shell),
                DriverInjectorEngine.inspectInstalledEmbeddedConfigs(ctx, pkgs)
            )
        }
        val vaults = withContext(Dispatchers.IO) {
            GameDataVault.inspectAllVaults(pkgs, hasRoot, shell)
        }
        _installedRulePackages.value = installed
        _patchedPackages.value = patched
        _installedEmbeddedStatus.value = embedded
        _gameDataVaults.value = vaults
        if (shell.rootCheck()) {
            val backups = withContext(Dispatchers.IO) {
                pkgs.filter { DriverInjectorEngine.hasRootBackup(it, shell) }.toSet()
            }
            _rootBackupPackages.value = backups
        } else {
            _rootBackupPackages.value = emptySet()
        }
    }

    fun loadInstalledApps() = runTask {
        val pm = getApplication<Application>().packageManager
        val list = withContext(Dispatchers.IO) {
            pm.getInstalledApplications(0)
                .filter { it.packageName != getApplication<Application>().packageName }
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { appInfo ->
                    val isSys = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
                        .getOrNull()?.ifBlank { appInfo.packageName } ?: appInfo.packageName
                    InstalledAppEntry(appInfo.packageName, label, isSys)
                }
                .sortedWith(compareBy<InstalledAppEntry> { it.isSystem }.thenBy { it.label.lowercase() })
        }
        _installedApps.value = list
    }

    fun detectGraphicsApiForPackage(packageName: String) = runQuietTask {
        val ctx = getApplication<Application>().applicationContext
        withContext(Dispatchers.IO) { AppGraphicsApiDetector.detect(ctx, packageName) }
        _appGraphicsApis.value = AppGraphicsApiDetector.snapshotAll()
    }

    private suspend fun detectGraphicsApisForRulesInternal(ctx: Context) {
        val pkgs = _rules.value.map { it.packageName }.distinct()
        if (pkgs.isEmpty()) return
        withContext(Dispatchers.IO) {
            pkgs.forEach { AppGraphicsApiDetector.detect(ctx, it) }
        }
        _appGraphicsApis.value = AppGraphicsApiDetector.snapshotAll()
    }

    // ---------- Wrapper Lab: Native Stock Inspector & Wrapper Builder ----------

    fun inspectStockVulkan() = runTask {
        val profile = withContext(Dispatchers.IO) { StockVulkanInspector.inspect() }
        _stockVulkanProfile.value = profile
        _panvkTelemetry.value = PanvkForgeEngine.inspectHardware(profile)
        if (profile.success) {
            val missingRec = WrapperCatalog.recommendedExtensionsFor(profile).size
            val msg = "Driver nativo analisado: ${profile.deviceName} · Vulkan ${profile.apiVersion} · ${profile.extensions.size} extensões ($missingRec sugestões prontas)."
            recordLog("Inspecionar Driver Nativo", msg, false)
            showInfo(msg)
        } else {
            val msg = "Falha ao inspecionar driver nativo: ${profile.error}"
            recordLog("Inspecionar Driver Nativo", msg, true)
            _feedback.value = UiFeedback(text = msg, isError = true)
        }
    }

    fun buildVulkanWrapper(config: WrapperBuildConfig) = runTask {
        val ctx = getApplication<Application>().applicationContext
        try {
            _progressText.value = "Empacotando wrapper nativo ${config.wrapperName}..."
            val result = withContext(Dispatchers.IO) {
                VulkanWrapperBuilder.buildAndImportWrapper(ctx, config, driverStore)
            }
            _drivers.value = driverStore.loadDrivers()
            _lastWrapperResult.value = result
            val msg = "Wrapper '${result.importedDriver.name}' gerado (+${result.totalExtensionsAdded} exts, +${result.totalFeaturesAdded} feats) e importado! Cópia em ${result.downloadsHint}"
            recordLog("Gerar Wrapper (${result.importedDriver.name})", msg, false)
            _feedback.value = UiFeedback(text = msg, isError = false)
        } finally {
            _progressText.value = null
        }
    }

    // ---------- PanVK Forge: Dedicated Mesa PanVK Compiler & Hub ----------

    fun savePanvkCloudConfig(cfg: PanvkCloudConfig) {
        val ctx = getApplication<Application>().applicationContext
        PanvkForgePrefs.save(ctx, cfg)
        _panvkCloudConfig.value = cfg
        showInfo("Configuração do GitHub Actions salva (${cfg.repoFullName}).")
    }

    fun dispatchPanvkCloudBuild(cfg: PanvkCloudConfig, recipe: PanvkBuildRecipe) = runTask {
        val ctx = getApplication<Application>().applicationContext
        PanvkForgePrefs.save(ctx, cfg)
        _panvkCloudConfig.value = cfg
        try {
            _progressText.value = "Disparando compilação Mesa PanVK (${recipe.sourcePreset}) no GitHub Actions..."
            val msg = withContext(Dispatchers.IO) { PanvkForgeEngine.dispatchCloudBuild(cfg, recipe) }
            recordLog("PanVK Forge (Cloud)", msg, false)
            _feedback.value = UiFeedback(text = msg, isError = false)
            delay(3500)
            val (runs, ownRels) = withContext(Dispatchers.IO) { PanvkForgeEngine.fetchCloudRuns(cfg) }
            _panvkCloudRuns.value = runs
            _panvkOwnReleases.value = ownRels
        } finally {
            _progressText.value = null
        }
    }

    fun refreshPanvkCloudRuns() = runTask {
        val cfg = _panvkCloudConfig.value
        val (runs, ownRels) = withContext(Dispatchers.IO) { PanvkForgeEngine.fetchCloudRuns(cfg) }
        _panvkCloudRuns.value = runs
        _panvkOwnReleases.value = ownRels
        if (runs.isNotEmpty()) {
            val latest = runs.first()
            showInfo("Status mais recente: ${latest.displayTitle} (${latest.status}${if (latest.conclusion.isNotBlank()) " · ${latest.conclusion}" else ""})")
        }
    }

    fun refreshPanvkCommunityHub() = runTask {
        try {
            _progressText.value = "Consultando últimas builds PanVK no GitHub..."
            val gpu = _panvkTelemetry.value.gpuName
            val tok = _panvkCloudConfig.value.githubToken
            val list = withContext(Dispatchers.IO) { PanvkForgeEngine.fetchCommunityReleases(gpu, tok) }
            _panvkCommunityReleases.value = list
            val msg = if (list.isNotEmpty()) "${list.size} builds PanVK encontradas no Hub Comunitário."
            else "Não foi possível consultar o GitHub agora (verifique sua conexão ou limite da API)."
            recordLog("PanVK Hub", msg, list.isEmpty())
            _feedback.value = UiFeedback(text = msg, isError = list.isEmpty())
        } finally {
            _progressText.value = null
        }
    }

    fun downloadAndImportPanvkRelease(release: PanvkReleasePackage) = runTask {
        val ctx = getApplication<Application>().applicationContext
        try {
            val tok = _panvkCloudConfig.value.githubToken
            val imported = withContext(Dispatchers.IO) {
                PanvkForgeEngine.downloadAndImportPanvkZip(ctx, release, driverStore, tok) { step ->
                    _progressText.value = step
                }
            }
            _drivers.value = driverStore.loadDrivers()
            _lastImportedPanvk.value = imported
            val msg = "PanVK '${imported.name}' baixado e importado (${imported.primaryLibName})! Pronto para testar ou injetar."
            recordLog("Baixar PanVK (${release.tagName})", msg, false)
            _feedback.value = UiFeedback(text = msg, isError = false)
        } finally {
            _progressText.value = null
        }
    }

    fun savePanvkLocalScript(recipe: PanvkBuildRecipe) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val path = withContext(Dispatchers.IO) { PanvkForgeEngine.saveScriptToDownloads(ctx, recipe) }
        val msg = "Script PanVK salvo em $path!"
        recordLog("Script PanVK Local", msg, false)
        showInfo(msg)
    }

    fun copyPanvkLocalScript(recipe: PanvkBuildRecipe) {
        val ctx = getApplication<Application>().applicationContext
        val script = PanvkForgeEngine.generateLocalBuildScript(recipe)
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("build_panvk.sh", script))
        showInfo("Script completo de compilação PanVK copiado para a área de transferência!")
    }

    fun applyPanvkRuntimeTuningToApps(tuning: PanvkRuntimeTuning) = runTask {
        val envMap = tuning.toEnvMap()
        val driversById = _drivers.value.associateBy { it.id }
        var updatedCount = 0
        val newRules = _rules.value.map { rule ->
            val drv = driversById[rule.vulkanDriverId]
            val isPanvk = drv != null && (
                drv.name.contains("panvk", ignoreCase = true) ||
                    drv.primaryLibName.contains("panfrost", ignoreCase = true) ||
                    drv.name.contains("malisx", ignoreCase = true)
                )
            if (isPanvk) {
                updatedCount++
                val mergedEnv = rule.envVars.toMutableMap().apply {
                    remove("PAN_I_WANT_A_BROKEN_VULKAN_DRIVER")
                    remove("PAN_MESA_DEBUG")
                    remove("MESA_VK_WSI_PRESENT_MODE")
                    remove("MESA_SHADER_CACHE_DISABLE")
                    putAll(envMap)
                }
                rule.copy(envVars = mergedEnv)
            } else {
                rule
            }
        }
        if (updatedCount == 0) {
            _feedback.value = UiFeedback(
                text = "Nenhum app na aba Apps está usando driver PanVK ainda. Adicione um app com PanVK primeiro!",
                isError = true
            )
            return@runTask
        }
        settingsStore.saveRules(newRules)
        _rules.value = newRules
        val msg = "Tuning PanVK aplicado em $updatedCount app(s) (${envMap.size} variável(is) Mesa)!"
        recordLog("PanVK Runtime Tuning", msg, false)
        showInfo(msg)
    }

    // ---------- PanVK Forge Embedded Terminal Actions ----------

    fun setTerminalUseRoot(useRoot: Boolean) {
        embeddedTerminal.setUseRootShell(useRoot)
    }

    fun runTerminalCommand(command: String) {
        embeddedTerminal.runInteractiveCommand(command)
    }

    fun runTerminalAudit() {
        embeddedTerminal.runEnvironmentAudit()
    }

    fun runTerminalAutoSetup() {
        embeddedTerminal.runAutoSetupEnvironment(isEffectiveRootMode())
    }

    fun runTerminalBuildPanvk(recipe: PanvkBuildRecipe) {
        embeddedTerminal.runPanvkBuildRecipe(recipe) { zipFile ->
            importZipFileFromTerminal(zipFile.absolutePath)
        }
    }

    fun stopTerminalProcess() {
        embeddedTerminal.stopActiveProcess()
        showInfo("Processo interrompido (Ctrl+C).")
    }

    fun clearTerminal() {
        embeddedTerminal.clear()
    }

    fun copyTerminalOutput() {
        val ctx = getApplication<Application>().applicationContext
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("klee_panvk_terminal.log", embeddedTerminal.exportText()))
        showInfo("Saída do terminal copiada para a área de transferência!")
    }

    fun exportPanvkCompileLog(recipe: PanvkBuildRecipe?, onReady: (File, String) -> Unit) {
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>().applicationContext
                val report = withContext(Dispatchers.IO) {
                    embeddedTerminal.buildCompilationLogReport(_panvkTelemetry.value, recipe)
                }
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val logsDir = File(ctx.cacheDir, "logs").apply { mkdirs() }
                val file = File(logsDir, "klee_panvk_compile_$ts.txt")
                withContext(Dispatchers.IO) {
                    file.writeText(report)
                    // Also save a persistent copy in Download/KLEE-Driver-Injector when accessible
                    runCatching {
                        val dlDir = File(
                            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                            "KLEE-Driver-Injector"
                        )
                        if (dlDir.exists() || dlDir.mkdirs()) {
                            File(dlDir, file.name).writeText(report)
                        }
                    }
                }
                recordLog("Exportar Log PanVK", "Log de compilação gerado (${report.length} bytes)", false)
                onReady(file, report)
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                recordLog("Exportar Log PanVK", msg, true)
                _feedback.value = UiFeedback(text = msg, isError = true)
            }
        }
    }

    fun importZipFileFromTerminal(zipPath: String) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val f = File(zipPath)
        if (!f.isFile) error("Arquivo .zip não encontrado: $zipPath")
        val imported = withContext(Dispatchers.IO) { driverStore.importFromZip(Uri.fromFile(f)) }
        val savedPath = withContext(Dispatchers.IO) {
            runCatching { PanvkForgeEngine.saveZipFileToDownloads(ctx, f) }.getOrNull()
        }
        _drivers.value = driverStore.loadDrivers()
        _lastImportedPanvk.value = imported
        val dlNote = if (savedPath != null) " · Salvo em $savedPath" else ""
        val msg = "PanVK '${imported.name}' importado (${imported.primaryLibName})$dlNote!"
        recordLog("Importar Build Local", msg, false)
        _feedback.value = UiFeedback(text = msg, isError = false)
    }

    fun saveBuiltZipToDownloads(zipPath: String) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val f = File(zipPath)
        if (!f.isFile) error("Arquivo .zip não encontrado: $zipPath")
        val savedPath = withContext(Dispatchers.IO) {
            PanvkForgeEngine.saveZipFileToDownloads(ctx, f)
        }
        val msg = "Driver salvo em: $savedPath"
        recordLog("Salvar Driver em Downloads", msg, false)
        _feedback.value = UiFeedback(text = msg, isError = false)
    }

    fun saveDriverToDownloads(driver: VulkanDriverPackage) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val savedPath = withContext(Dispatchers.IO) {
            PanvkForgeEngine.exportDriverPackageToDownloads(ctx, driver)
        }
        val msg = "Driver '${driver.name}' salvo em: $savedPath"
        recordLog("Salvar Driver em Downloads", msg, false)
        _feedback.value = UiFeedback(text = msg, isError = false)
    }

    // ---------- Drivers (.zip) — Works 100% WITHOUT Root! ----------

    fun importDriverZip(uri: Uri) = runTask {
        val pkg = withContext(Dispatchers.IO) { driverStore.importFromZip(uri) }
        _drivers.value = driverStore.loadDrivers()
        val msg = "Driver '${pkg.name}' importado (${pkg.primaryLibName})!"
        recordLog("Importar Driver .zip", msg, false)
        _feedback.value = UiFeedback(text = msg, isError = false)
    }

    fun deleteDriver(driverId: String) = runTask {
        val updated = withContext(Dispatchers.IO) { driverStore.deleteDriver(driverId) }
        _drivers.value = updated
        val fixedRules = _rules.value.map {
            if (it.vulkanDriverId == driverId) it.copy(vulkanDriverId = "SYSTEM") else it
        }
        settingsStore.saveRules(fixedRules)
        _rules.value = fixedRules
        recordLog("Remover Driver", "Driver $driverId removido.", false)
        showInfo("Driver removido.")
    }

    fun probeDriver(driver: VulkanDriverPackage) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val res = withContext(Dispatchers.IO) { AdrenoToolsProbe.probeDriver(ctx, driver) }
        _probeResult.value = res
        val msg = if (res.success) {
            "AdrenoTools OK: ${res.deviceName} · Vulkan ${res.apiVersion} (${res.driverName.ifBlank { driver.name }}) · ${res.extensionCount} exts em ${res.elapsedMs}ms"
        } else {
            "Teste falhou (${driver.name}): ${res.error}"
        }
        recordLog("Testar Driver (${driver.name})", msg, !res.success)
        _feedback.value = UiFeedback(text = msg, isError = !res.success)
    }

    // ---------- App Rules ----------

    fun saveRule(rule: AppDriverRule) = runTask {
        val updated = (_rules.value.filterNot { it.packageName == rule.packageName } + rule)
            .sortedBy { it.appLabel.lowercase() }
        settingsStore.saveRules(updated)
        _rules.value = updated

        val angleNote = if (isEffectiveRootMode()) {
            withContext(Dispatchers.IO) { DriverInjectorEngine.applyAnglePrivileged(rule.packageName, rule.forceVulkanAngle, shell) }
        } else {
            if (rule.forceVulkanAngle) "ANGLE: use 'ADB ANGLE'" else "ANGLE OFF"
        }

        if (isEffectiveRootMode() && _patchedPackages.value.contains(rule.packageName)) {
            val driver = if (rule.vulkanDriverId == "SYSTEM") null
            else _drivers.value.firstOrNull { it.id == rule.vulkanDriverId }
            withContext(Dispatchers.IO) {
                runCatching { DriverInjectorEngine.stageDriverConfigRoot(rule.packageName, driver, rule.envVars, shell) }
            }
        }

        val envSummary = if (rule.envVars.isNotEmpty()) ", env=${rule.envVars.size}" else ""
        recordLog("Salvar Regra (${rule.appLabel})", "driver=${rule.vulkanDriverId}, angle=${rule.forceVulkanAngle}$envSummary | $angleNote", false)
        detectGraphicsApiForPackage(rule.packageName)
        refreshPatchedStates()
        if (isEffectiveRootMode()) {
            showInfo("Regra salva para ${rule.appLabel}!")
        } else {
            val angleTip = if (rule.forceVulkanAngle) " (ANGLE sem Root requer tocar em 'ADB ANGLE'.)" else ""
            showInfo("Regra salva! No Modo Sem Root, toque em 'Gerar APK' e depois em 'Instalar' para aplicar no app.$angleTip")
        }
    }

    fun deleteRule(packageName: String) = runTask {
        val removed = _rules.value.firstOrNull { it.packageName == packageName }
        val updated = _rules.value.filterNot { it.packageName == packageName }
        settingsStore.saveRules(updated)
        _rules.value = updated
        if (removed?.forceVulkanAngle == true && shell.rootCheck()) {
            withContext(Dispatchers.IO) { DriverInjectorEngine.applyAnglePrivileged(packageName, false, shell) }
        }
        showInfo("App removido${removed?.let { ": ${it.appLabel}" } ?: ""}.")
    }

    // ---------- Root Injection / Restore / Launch / Verify ----------

    fun injectAppRoot(rule: AppDriverRule) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val driver = if (rule.vulkanDriverId == "SYSTEM") null
        else _drivers.value.firstOrNull { it.id == rule.vulkanDriverId }
        try {
            _progressText.value = "Iniciando injeção em ${rule.appLabel}..."
            val outcome = withContext(Dispatchers.IO) {
                DriverInjectorEngine.patchAndInstallRoot(
                    context = ctx,
                    packageName = rule.packageName,
                    driver = driver,
                    envVars = rule.envVars,
                    preserveOriginalSignature = rule.preserveOriginalSignature,
                    savedOriginalSignature = rule.toSavedSignatureInfo(),
                    shell = shell,
                    onProgress = { _progressText.value = it }
                )
            }
            outcome.originalSignature?.let { sig -> persistExtractedSignature(rule.packageName, sig) }
            refreshPatchedStatesInternal(ctx)
            val isErr = !outcome.message.startsWith("OK")
            recordLog("Injetar Driver (${rule.appLabel})", outcome.message, isErr)
            _feedback.value = UiFeedback(text = outcome.message, isError = isErr)
        } finally {
            _progressText.value = null
        }
    }

    fun restoreOriginalRoot(rule: AppDriverRule) = runTask {
        val ctx = getApplication<Application>().applicationContext
        try {
            _progressText.value = "Restaurando APK original de ${rule.appLabel}..."
            val res = withContext(Dispatchers.IO) {
                DriverInjectorEngine.restoreOriginalRoot(
                    packageName = rule.packageName,
                    shell = shell,
                    onProgress = { _progressText.value = it }
                )
            }
            refreshPatchedStatesInternal(ctx)
            val isErr = !res.startsWith("OK")
            recordLog("Restaurar Original (${rule.appLabel})", res, isErr)
            _feedback.value = UiFeedback(text = res, isError = isErr)
        } finally {
            _progressText.value = null
        }
    }

    fun launchApp(rule: AppDriverRule) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val driver = if (rule.vulkanDriverId == "SYSTEM") null
        else _drivers.value.firstOrNull { it.id == rule.vulkanDriverId }

        if (isEffectiveRootMode()) {
            val angleRes = withContext(Dispatchers.IO) {
                DriverInjectorEngine.applyAnglePrivileged(rule.packageName, rule.forceVulkanAngle, shell)
            }
            if (_patchedPackages.value.contains(rule.packageName)) {
                val stageRes = withContext(Dispatchers.IO) {
                    DriverInjectorEngine.stageDriverConfigRoot(rule.packageName, driver, rule.envVars, shell)
                }
                recordLog("Configurar Driver (${rule.appLabel})", stageRes, !stageRes.startsWith("OK"))
                if (!stageRes.startsWith("OK")) error(stageRes)
            }
            val launchRes = withContext(Dispatchers.IO) { DriverInjectorEngine.launchAppClean(ctx, rule.packageName, shell) }
            val isErr = !launchRes.startsWith("OK")
            val envTag = if (rule.envVars.isNotEmpty()) " + ${rule.envVars.size} env" else ""
            val msg = "${rule.appLabel} aberto (${driver?.name ?: "Padrão do Sistema"}$envTag${if (rule.forceVulkanAngle) " + ANGLE" else ""})"
            recordLog("Lançar ${rule.appLabel}", "$msg | $angleRes | $launchRes", isErr)
            _feedback.value = UiFeedback(text = if (isErr) launchRes else msg, isError = isErr)
            if (!isErr) startPostLaunchVerification(rule, driver)
        } else {
            val launchRes = withContext(Dispatchers.IO) { DriverInjectorEngine.launchAppClean(ctx, rule.packageName, shell) }
            val isErr = !launchRes.startsWith("OK")
            recordLog("Abrir ${rule.appLabel}", launchRes, isErr)
            _feedback.value = UiFeedback(text = launchRes, isError = isErr)
        }
    }

    private fun startPostLaunchVerification(rule: AppDriverRule, driver: VulkanDriverPackage?) {
        verifyJob?.cancel()
        verifyJob = viewModelScope.launch {
            _verification.value = VulkanVerificationResult(
                packageName = rule.packageName,
                appLabel = rule.appLabel,
                driverName = driver?.name ?: "Padrão do Sistema",
                status = VulkanLoadStatus.CHECKING,
                summary = "Monitorando carregamento do driver em ${rule.appLabel}...",
                timestamp = timeFormat.format(Date())
            )
            val delays = listOf(1800L, 2200L, 2500L)
            var last: VulkanVerificationResult? = null
            for ((idx, ms) in delays.withIndex()) {
                delay(ms)
                val res = withContext(Dispatchers.IO) {
                    DriverInjectorEngine.verifyAppDriver(rule.packageName, rule.appLabel, driver, shell)
                }
                last = res
                if (res.status == VulkanLoadStatus.LOADED_CUSTOM ||
                    (res.status == VulkanLoadStatus.ERROR_DETECTED && idx >= 1) ||
                    idx == delays.lastIndex
                ) {
                    break
                }
            }
            last?.let { res ->
                _verification.value = res
                updateRuntimeGraphicsApi(res)
                val isErr = res.status == VulkanLoadStatus.ERROR_DETECTED
                recordLog("Verificar (${rule.appLabel})", "[${res.status}] ${res.summary}", isErr)
            }
        }
    }

    fun verifyNow(rule: AppDriverRule) = runTask {
        val driver = if (rule.vulkanDriverId == "SYSTEM") null
        else _drivers.value.firstOrNull { it.id == rule.vulkanDriverId }
        val res = withContext(Dispatchers.IO) {
            DriverInjectorEngine.verifyAppDriver(rule.packageName, rule.appLabel, driver, shell)
        }
        _verification.value = res
        updateRuntimeGraphicsApi(res)
        val isErr = res.status == VulkanLoadStatus.ERROR_DETECTED
        recordLog("Verificar (${rule.appLabel})", "[${res.status}] ${res.summary}", isErr)
        _feedback.value = UiFeedback(text = res.summary, isError = isErr)
    }

    private fun updateRuntimeGraphicsApi(res: VulkanVerificationResult) {
        if (res.pid == null) return
        val mapsLower = res.matchedMaps.map { it.lowercase(Locale.US) }
        val hasVulkanIcd = mapsLower.any {
            it.contains("panfrost") || it.contains("panvk") || it.contains("turnip") ||
                it.contains("klee_adrenotools/driver") || it.contains("klee_vk_wrapper") || it.contains("vulkan.")
        }
        val hasStockGles = mapsLower.any {
            it.contains("libgles_mali") || it.contains("libglesv2") || it.contains("libegl")
        }
        val updated = AppGraphicsApiDetector.recordRuntimeObservation(
            packageName = res.packageName,
            hasVulkanIcd = hasVulkanIcd,
            hasAngle = res.angleLoaded,
            hasStockGles = hasStockGles
        )
        if (updated != null) {
            _appGraphicsApis.value = AppGraphicsApiDetector.snapshotAll()
        }
    }

    // ---------- No-Root Mode: Build Embedded APK + Install ----------

    fun buildNoRootApk(rule: AppDriverRule) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val driver = _drivers.value.firstOrNull { it.id == rule.vulkanDriverId }
            ?: error("Selecione um driver Vulkan .zip na regra antes de gerar o APK Sem Root.")
        try {
            _progressText.value = "Gerando APK com ${driver.name} embutido..."
            val bundle = withContext(Dispatchers.IO) {
                DriverInjectorEngine.buildNoRootPatchedApks(
                    context = ctx,
                    packageName = rule.packageName,
                    appLabel = rule.appLabel,
                    driver = driver,
                    envVars = rule.envVars,
                    preserveOriginalSignature = rule.preserveOriginalSignature,
                    savedOriginalSignature = rule.toSavedSignatureInfo(),
                    driverStore = driverStore,
                    onProgress = { _progressText.value = it }
                )
            }
            bundle.originalSignature?.let { sig -> persistExtractedSignature(rule.packageName, sig) }
            _noRootBundles.value = _noRootBundles.value + (rule.packageName to bundle)
            val envHint = if (bundle.envCount > 0) " + ${bundle.envCount} env" else ""
            val sigHint = if (rule.preserveOriginalSignature && bundle.originalSignature != null) " + Assinatura Original" else ""
            val msg = "APK gerado (${bundle.apkFiles.size} arquivo(s)$envHint$sigHint) em ${bundle.downloadsHint}! Desinstale o original se necessário e toque em '2. Instalar'."
            recordLog("Gerar APK (${rule.appLabel})", msg, false)
            _feedback.value = UiFeedback(text = msg, isError = false)
        } finally {
            _progressText.value = null
        }
    }

    fun installNoRootBundle(packageName: String) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val bundle = _noRootBundles.value[packageName]
            ?: error("Gere o APK primeiro tocando em 'Gerar APK com Driver'.")
        installBundleInternal(ctx, bundle, preferPrivileged = isEffectiveRootMode())
    }

    // ---------- External .apk / .apks / .xapk Archive Patcher ----------

    fun inspectExternalArchive(uri: Uri) = runTask {
        val ctx = getApplication<Application>().applicationContext
        _externalPreview.value?.stageDir?.deleteRecursively()
        _externalPreview.value = null
        try {
            _progressText.value = "Lendo arquivo externo (.apk / .apks / .xapk)..."
            val preview = withContext(Dispatchers.IO) {
                DriverInjectorEngine.inspectExternalArchive(ctx, uri) { _progressText.value = it }
            }
            _externalPreview.value = preview
            val sigTag = preview.originalSignature?.sha256?.take(17)?.let { ", sig=$it..." } ?: ""
            recordLog(
                "Analisar Arquivo Externo",
                "${preview.fileName} -> ${preview.appLabel} (${preview.packageName} v${preview.versionName}, ${preview.apkCount} APK(s)$sigTag)",
                false
            )
        } finally {
            _progressText.value = null
        }
    }

    fun dismissExternalPreview() {
        _externalPreview.value?.stageDir?.deleteRecursively()
        _externalPreview.value = null
    }

    fun patchExternalArchive(
        preview: ExternalArchivePreview,
        driverId: String,
        envVars: Map<String, String>,
        preserveOriginalSignature: Boolean,
        addRuleForApp: Boolean
    ) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val driver = _drivers.value.firstOrNull { it.id == driverId }
            ?: error("Importe e selecione um driver Vulkan .zip antes de aplicar o patch.")
        _externalPreview.value = null
        try {
            _progressText.value = "Injetando ${driver.name} em ${preview.fileName}..."
            val bundle = withContext(Dispatchers.IO) {
                DriverInjectorEngine.patchExternalArchive(
                    context = ctx,
                    preview = preview,
                    driver = driver,
                    envVars = envVars,
                    preserveOriginalSignature = preserveOriginalSignature,
                    driverStore = driverStore,
                    onProgress = { _progressText.value = it }
                )
            }
            _externalBundle.value = bundle
            _noRootBundles.value = _noRootBundles.value + (bundle.packageName to bundle)

            if (addRuleForApp) {
                val existing = _rules.value.firstOrNull { it.packageName == bundle.packageName }
                val sig = bundle.originalSignature
                val newRule = AppDriverRule(
                    packageName = bundle.packageName,
                    appLabel = bundle.appLabel,
                    vulkanDriverId = driver.id,
                    forceVulkanAngle = existing?.forceVulkanAngle ?: false,
                    envVars = envVars,
                    preserveOriginalSignature = preserveOriginalSignature,
                    originalSigSha256 = sig?.sha256 ?: existing?.originalSigSha256.orEmpty(),
                    originalSigSubject = sig?.subject ?: existing?.originalSigSubject.orEmpty(),
                    originalSigBase64 = sig?.certsBase64?.firstOrNull() ?: existing?.originalSigBase64.orEmpty()
                )
                val updated = (_rules.value.filterNot { it.packageName == bundle.packageName } + newRule)
                    .sortedBy { it.appLabel.lowercase() }
                settingsStore.saveRules(updated)
                _rules.value = updated
                refreshPatchedStatesInternal(ctx)
            } else {
                bundle.originalSignature?.let { sig -> persistExtractedSignature(bundle.packageName, sig) }
            }

            val envTag = if (envVars.isNotEmpty()) " + ${envVars.size} env" else ""
            val sigTag = if (preserveOriginalSignature && bundle.originalSignature != null) " + Assinatura Original" else ""
            val msg = "Arquivo externo pronto: ${bundle.appLabel} (${bundle.apkFiles.size} APK(s)$envTag$sigTag) salvo em ${bundle.downloadsHint}!"
            recordLog("Patch Arquivo Externo (${bundle.appLabel})", msg, false)
            _feedback.value = UiFeedback(text = msg, isError = false)
        } finally {
            _progressText.value = null
        }
    }

    private fun persistExtractedSignature(
        packageName: String,
        sig: OriginalSignatureInfo
    ) {
        val current = _rules.value.firstOrNull { it.packageName == packageName } ?: return
        val firstCert = sig.certsBase64.firstOrNull().orEmpty()
        if (firstCert.isBlank()) return
        val updatedRule = current.copy(
            originalSigSha256 = sig.sha256,
            originalSigSubject = sig.subject,
            originalSigBase64 = firstCert
        )
        val updated = (_rules.value.filterNot { it.packageName == packageName } + updatedRule)
            .sortedBy { it.appLabel.lowercase() }
        settingsStore.saveRules(updated)
        _rules.value = updated
    }

    fun installExternalBundle() = runTask {
        val ctx = getApplication<Application>().applicationContext
        val bundle = _externalBundle.value ?: error("Nenhum APK externo gerado.")
        installBundleInternal(ctx, bundle, preferPrivileged = isEffectiveRootMode())
    }

    fun dismissExternalBundle() {
        _externalBundle.value = null
    }

    private suspend fun installBundleInternal(
        ctx: Context,
        bundle: NoRootPatchedBundle,
        preferPrivileged: Boolean
    ) {
        if (preferPrivileged && shell.rootCheck()) {
            try {
                _progressText.value = "Instalando ${bundle.appLabel} (${bundle.apkFiles.size} APK(s))..."
                val needsUninstall = _installedRulePackages.value.contains(bundle.packageName) &&
                    !_patchedPackages.value.contains(bundle.packageName)
                val res = withContext(Dispatchers.IO) {
                    DriverInjectorEngine.installApksViaPrivileged(
                        packageName = bundle.packageName,
                        apkFiles = bundle.apkFiles,
                        uninstallFirst = needsUninstall || bundle.fromExternalFile,
                        shell = shell
                    )
                }
                val isErr = !res.startsWith("OK")
                recordLog("Instalar APK (${bundle.appLabel})", res, isErr)
                _feedback.value = UiFeedback(text = res, isError = isErr)
                refreshPatchedStatesInternal(ctx)
            } finally {
                _progressText.value = null
            }
        } else {
            withContext(Dispatchers.IO) {
                DriverInjectorEngine.installApksViaPackageInstaller(ctx, bundle.packageName, bundle.apkFiles)
            }
            showInfo("Abrindo instalador do Android para ${bundle.appLabel}...")
        }
    }

    fun requestUninstallOriginal(packageName: String) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val hasRoot = isEffectiveRootMode() && shell.rootCheck()

        // 1. Automatically protect game data (Android/data, Android/obb, Android/media) in KLEE_GameData_Vault BEFORE uninstalling!
        _progressText.value = "Protegendo dados do jogo ($packageName) no Cofre KLEE..."
        try {
            val vaultRes = withContext(Dispatchers.IO) {
                if (hasRoot) GameDataVault.backupGameDataRoot(packageName, shell)
                else GameDataVault.backupGameDataNoRoot(packageName)
            }
            refreshPatchedStatesInternal(ctx)

            if (vaultRes.needsAllFilesPermission) {
                GameDataVault.openAllFilesAccessSettings(ctx)
                recordLog("Cofre de Dados ($packageName)", vaultRes.message, true)
                _feedback.value = UiFeedback(
                    text = "${vaultRes.message} Depois toque novamente em '1. Proteger & Desinstalar'.",
                    isError = true
                )
                return@runTask
            }

            if (vaultRes.movedCount > 0 || vaultRes.restrictedFolders.isNotEmpty()) {
                recordLog("Cofre de Dados ($packageName)", vaultRes.message, !vaultRes.success)
            }

            // 2. Now launch Android's uninstall dialog with game data safely moved out of harm's way!
            val ok = runCatching {
                DriverInjectorEngine.uninstallViaPackageInstaller(ctx, packageName)
                true
            }.getOrElse { piErr ->
                recordLog("Desinstalar ($packageName)", "PackageInstaller.uninstall falhou (${piErr.message}); tentando ACTION_DELETE...", false)
                runCatching {
                    ctx.startActivity(DriverInjectorEngine.createUninstallIntent(packageName))
                    true
                }.getOrElse {
                    runCatching {
                        ctx.startActivity(DriverInjectorEngine.createAppSettingsIntent(packageName))
                        true
                    }.getOrDefault(false)
                }
            }

            if (ok) {
                val vaultHint = if (vaultRes.movedCount > 0) "🛡 ${vaultRes.message} " else if (vaultRes.restrictedFolders.isNotEmpty()) "⚠ ${vaultRes.message} " else ""
                _feedback.value = UiFeedback(
                    text = "${vaultHint}Confirme a desinstalação de $packageName e toque em '2. Instalar' — seus dados serão realocados automaticamente!",
                    isError = false
                )
            } else {
                val err = "Não foi possível abrir o desinstalador para $packageName. Remova manualmente em Configurações > Apps."
                recordLog("Desinstalar ($packageName)", err, true)
                _feedback.value = UiFeedback(text = err, isError = true)
            }
        } finally {
            _progressText.value = null
        }
    }

    fun backupGameDataNow(packageName: String) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val hasRoot = isEffectiveRootMode() && shell.rootCheck()
        _progressText.value = "Movendo dados de $packageName para o Cofre KLEE..."
        try {
            val res = withContext(Dispatchers.IO) {
                if (hasRoot) GameDataVault.backupGameDataRoot(packageName, shell)
                else GameDataVault.backupGameDataNoRoot(packageName)
            }
            if (res.needsAllFilesPermission) {
                GameDataVault.openAllFilesAccessSettings(ctx)
            }
            refreshPatchedStatesInternal(ctx)
            recordLog("Mover Dados p/ Cofre ($packageName)", res.message, !res.success)
            _feedback.value = UiFeedback(text = res.message, isError = !res.success)
        } finally {
            _progressText.value = null
        }
    }

    fun restoreGameDataNow(packageName: String) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val hasRoot = isEffectiveRootMode() && shell.rootCheck()
        _progressText.value = "Realocando dados de $packageName para o lugar original..."
        try {
            val res = withContext(Dispatchers.IO) {
                if (hasRoot) GameDataVault.restoreGameDataRoot(packageName, shell)
                else GameDataVault.restoreGameDataNoRoot(packageName)
            }
            if (res.needsAllFilesPermission) {
                GameDataVault.openAllFilesAccessSettings(ctx)
            }
            refreshPatchedStatesInternal(ctx)
            recordLog("Realocar Dados ($packageName)", res.message, !res.success)
            _feedback.value = UiFeedback(text = res.message, isError = !res.success)
        } finally {
            _progressText.value = null
        }
    }

    private fun autoRestoreVaultIfPresent(packageName: String) = runQuietTask {
        val ctx = getApplication<Application>().applicationContext
        val hasRoot = isEffectiveRootMode() && shell.rootCheck()
        val st = withContext(Dispatchers.IO) { GameDataVault.inspectVaultStatus(packageName, hasRoot, shell) }
        if (st.hasVaultData) {
            val res = withContext(Dispatchers.IO) {
                if (hasRoot) GameDataVault.restoreGameDataRoot(packageName, shell)
                else GameDataVault.restoreGameDataNoRoot(packageName)
            }
            recordLog("Auto-Realocar Dados ($packageName)", res.message, !res.success)
            if (res.movedCount > 0 || !res.success) {
                _feedback.value = UiFeedback(text = "🛡 ${res.message}", isError = !res.success)
            }
        }
        refreshPatchedStatesInternal(ctx)
    }

    fun copyAdbAngleCommand(packageName: String, enable: Boolean) {
        val ctx = getApplication<Application>().applicationContext
        val cmd = DriverInjectorEngine.buildAdbAngleCommand(packageName, enable)
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ADB ANGLE", cmd))
        showInfo("Comando ADB copiado! Execute no PC para ${if (enable) "ativar" else "desativar"} ANGLE.")
    }

    // ---------- Export Diagnostic Log ----------

    fun exportDiagnosticLog(onReady: (File, String) -> Unit) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val report = withContext(Dispatchers.IO) {
            val base = DriverInjectorEngine.buildDiagnosticReport(
                status = _systemStatus.value,
                drivers = _drivers.value,
                rules = _rules.value,
                patchedPackages = _patchedPackages.value,
                lastProbe = _probeResult.value,
                lastVerification = _verification.value,
                logs = _logs.value
            )
            val compileLog = embeddedTerminal.buildCompilationLogReport(_panvkTelemetry.value, null)
            "$base\n\n$compileLog"
        }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val logsDir = File(ctx.cacheDir, "logs").apply { mkdirs() }
        val file = File(logsDir, "klee_driver_injector_$ts.txt")
        withContext(Dispatchers.IO) { file.writeText(report) }
        recordLog("Exportar Log", "Relatório gerado (${report.length} bytes)", false)
        showInfo("Relatório pronto para compartilhar!")
        onReady(file, report)
    }

    fun clearLogs() {
        _logs.value = emptyList()
        showInfo("Histórico limpo.")
    }

    private fun recordLog(action: String, detail: String, isError: Boolean) {
        val entry = ActionLogEntry(timeFormat.format(Date()), action, detail, isError)
        _logs.value = (listOf(entry) + _logs.value).take(120)
    }

    private fun runTask(block: suspend () -> Unit) {
        viewModelScope.launch {
            _busy.value = true
            try {
                block()
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                recordLog("Erro", msg, true)
                _feedback.value = UiFeedback(text = msg, isError = true)
            } finally {
                _busy.value = false
            }
        }
    }

    private fun runQuietTask(block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }
        }
    }
}
