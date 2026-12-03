package dev.klee.driverinjector

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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

    private val _rootBackupPackages = MutableStateFlow<Set<String>>(emptySet())
    val rootBackupPackages = _rootBackupPackages.asStateFlow()

    private val _noRootBundles = MutableStateFlow<Map<String, NoRootPatchedBundle>>(emptyMap())
    val noRootBundles = _noRootBundles.asStateFlow()

    private val _appGraphicsApis = MutableStateFlow<Map<String, AppGraphicsApiInfo>>(emptyMap())
    val appGraphicsApis = _appGraphicsApis.asStateFlow()

    private val _probeResult = MutableStateFlow<AdrenoToolsProbeResult?>(null)
    val probeResult = _probeResult.asStateFlow()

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

    fun isEffectiveRootMode(): Boolean = _systemStatus.value.hasRoot && !_forceNoRootMode.value

    fun setForceNoRootMode(forceNoRoot: Boolean) {
        settingsStore.saveForceNoRootMode(forceNoRoot)
        _forceNoRootMode.value = forceNoRoot
        showInfo(
            if (forceNoRoot) "Modo Sem Root ativado (gera APK com driver embutido para instalar ou compartilhar)."
            else if (_systemStatus.value.hasRoot) "Modo Root automático ativado (1-toque & troca instantânea)."
            else "Dispositivo sem Root detectado — usando Modo Sem Root."
        )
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
        refreshPatchedStates()
    }

    fun recheckRoot() = runTask {
        val ctx = getApplication<Application>().applicationContext
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
        _systemStatus.value = status
        refreshPatchedStatesInternal(ctx)
        val msg = if (status.hasRoot) {
            "Root detectado! ${status.rootDetail}"
        } else {
            "Root não concedido ao KLEE Driver Injector. Se usa KernelSU/Magisk, autorize o app no gerenciador de root e tente novamente."
        }
        recordLog("Revalidar Root", msg, !status.hasRoot)
        _feedback.value = UiFeedback(text = msg, isError = !status.hasRoot)
    }

    fun refreshOnResume() = runQuietTask {
        val ctx = getApplication<Application>().applicationContext
        if (!_systemStatus.value.hasRoot) {
            val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
            if (status.hasRoot) {
                _systemStatus.value = status
                recordLog("Detectar Root", "Root concedido: ${status.rootDetail}", false)
                showInfo("Root detectado! Modo 1-toque ativado.")
            }
        }
        refreshPatchedStatesInternal(ctx)
    }

    fun refreshAll() = runQuietTask {
        val ctx = getApplication<Application>().applicationContext
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
        _systemStatus.value = status
        _drivers.value = driverStore.loadDrivers()
        refreshPatchedStatesInternal(ctx)
        detectGraphicsApisForRulesInternal(ctx)
    }

    fun refreshPatchedStates() = runQuietTask {
        refreshPatchedStatesInternal(getApplication<Application>().applicationContext)
    }

    private suspend fun refreshPatchedStatesInternal(ctx: Context) {
        val pkgs = _rules.value.map { it.packageName }
        val (installed, patched) = withContext(Dispatchers.IO) {
            DriverInjectorEngine.detectInstalledPackages(ctx, pkgs) to
                DriverInjectorEngine.detectPatchedPackages(ctx, pkgs, shell)
        }
        _installedRulePackages.value = installed
        _patchedPackages.value = patched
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
        val ctx = getApplication<Application>().applicationContext
        val updated = (_rules.value.filterNot { it.packageName == rule.packageName } + rule)
            .sortedBy { it.appLabel.lowercase() }
        settingsStore.saveRules(updated)
        _rules.value = updated

        val angleNote = if (isEffectiveRootMode()) {
            withContext(Dispatchers.IO) { DriverInjectorEngine.applyAngleRoot(rule.packageName, rule.forceVulkanAngle, shell) }
        } else {
            if (rule.forceVulkanAngle) "ANGLE: use botão 'Copiar ADB' no modo Sem Root" else "ANGLE OFF"
        }
        var proxyNote = ""
        if (isEffectiveRootMode() && (_systemStatus.value.proxyHalMounted || rule.vulkanDriverId != "SYSTEM")) {
            val res = withContext(Dispatchers.IO) {
                DriverInjectorEngine.syncLiveProxyRoot(ctx, updated, _drivers.value, shell)
            }
            proxyNote = " | $res"
            _systemStatus.value = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
        }
        recordLog("Salvar Regra (${rule.appLabel})", "driver=${rule.vulkanDriverId}, angle=${rule.forceVulkanAngle} | $angleNote$proxyNote", proxyNote.contains("Erro"))
        detectGraphicsApiForPackage(rule.packageName)
        refreshPatchedStates()
        val okMsg = if (proxyNote.contains("OK ")) {
            "Regra salva e sincronizada via Proxy HAL (Zero-APK) para ${rule.appLabel}!"
        } else {
            "Regra salva para ${rule.appLabel}!"
        }
        showInfo(okMsg)
    }

    fun deleteRule(packageName: String) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val removed = _rules.value.firstOrNull { it.packageName == packageName }
        val updated = _rules.value.filterNot { it.packageName == packageName }
        settingsStore.saveRules(updated)
        _rules.value = updated
        if (removed?.forceVulkanAngle == true && shell.rootCheck()) {
            withContext(Dispatchers.IO) { DriverInjectorEngine.applyAngleRoot(packageName, false, shell) }
        }
        if (isEffectiveRootMode() && _systemStatus.value.proxyHalMounted) {
            withContext(Dispatchers.IO) { DriverInjectorEngine.syncLiveProxyRoot(ctx, updated, _drivers.value, shell) }
            _systemStatus.value = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
        }
        showInfo("App removido${removed?.let { ": ${it.appLabel}" } ?: ""}.")
    }

    // ---------- Root Zero-APK Proxy Vulkan HAL ----------

    fun syncProxyHalRoot() = runTask {
        val ctx = getApplication<Application>().applicationContext
        try {
            _progressText.value = "Sincronizando Proxy Vulkan HAL (Zero-APK)..."
            val res = withContext(Dispatchers.IO) {
                DriverInjectorEngine.syncLiveProxyRoot(
                    context = ctx,
                    rules = _rules.value,
                    drivers = _drivers.value,
                    shell = shell,
                    onProgress = { _progressText.value = it }
                )
            }
            _systemStatus.value = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
            val isErr = !res.startsWith("OK")
            recordLog("Ativar Proxy HAL (Zero-APK)", res, isErr)
            _feedback.value = UiFeedback(text = res, isError = isErr)
        } finally {
            _progressText.value = null
        }
    }

    fun deactivateProxyHalRoot() = runTask {
        val res = withContext(Dispatchers.IO) { DriverInjectorEngine.deactivateLiveProxyRoot(shell) }
        _systemStatus.value = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
        val isErr = !res.startsWith("OK")
        recordLog("Desativar Proxy HAL", res, isErr)
        _feedback.value = UiFeedback(text = res, isError = isErr)
    }

    // ---------- Root Legacy APK Patch / Restore / Launch / Verify ----------

    fun injectAppRoot(rule: AppDriverRule) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val driver = if (rule.vulkanDriverId == "SYSTEM") null
        else _drivers.value.firstOrNull { it.id == rule.vulkanDriverId }
        try {
            _progressText.value = "Iniciando injeção em ${rule.appLabel}..."
            val res = withContext(Dispatchers.IO) {
                DriverInjectorEngine.patchAndInstallRoot(
                    context = ctx,
                    packageName = rule.packageName,
                    driver = driver,
                    shell = shell,
                    onProgress = { _progressText.value = it }
                )
            }
            refreshPatchedStatesInternal(ctx)
            val isErr = !res.startsWith("OK")
            recordLog("Injetar APK (${rule.appLabel})", res, isErr)
            _feedback.value = UiFeedback(text = res, isError = isErr)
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
                DriverInjectorEngine.applyAngleRoot(rule.packageName, rule.forceVulkanAngle, shell)
            }
            var syncRes = "Stock"
            if (_patchedPackages.value.contains(rule.packageName)) {
                val stageRes = withContext(Dispatchers.IO) {
                    DriverInjectorEngine.stageDriverConfigRoot(rule.packageName, driver, shell)
                }
                recordLog("Configurar Driver (${rule.appLabel})", stageRes, !stageRes.startsWith("OK"))
                if (!stageRes.startsWith("OK")) error(stageRes)
                syncRes = stageRes
            } else if (driver != null || _systemStatus.value.proxyHalMounted) {
                _progressText.value = "Preparando Proxy Vulkan HAL (Zero-APK)..."
                try {
                    syncRes = withContext(Dispatchers.IO) {
                        DriverInjectorEngine.syncLiveProxyRoot(ctx, _rules.value, _drivers.value, shell)
                    }
                    _systemStatus.value = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell) }
                    recordLog("Proxy HAL (${rule.appLabel})", syncRes, !syncRes.startsWith("OK"))
                    if (!syncRes.startsWith("OK")) error(syncRes)
                } finally {
                    _progressText.value = null
                }
            }
            val launchRes = withContext(Dispatchers.IO) { DriverInjectorEngine.launchAppClean(ctx, rule.packageName, shell) }
            val isErr = !launchRes.startsWith("OK")
            val msg = "${rule.appLabel} aberto (${driver?.name ?: "Padrão do Sistema"}${if (rule.forceVulkanAngle) " + ANGLE" else ""} · Zero-APK)"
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
                    DriverInjectorEngine.verifyAppDriverRoot(rule.packageName, rule.appLabel, driver, shell)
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
            DriverInjectorEngine.verifyAppDriverRoot(rule.packageName, rule.appLabel, driver, shell)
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
                it.contains("klee_adrenotools/driver") || it.contains("vulkan.")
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

    // ---------- No-Root Mode: Build Embedded APK + PackageInstaller ----------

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
                    driverStore = driverStore,
                    onProgress = { _progressText.value = it }
                )
            }
            _noRootBundles.value = _noRootBundles.value + (rule.packageName to bundle)
            val msg = "APK gerado (${bundle.apkFiles.size} arquivo(s)) em ${bundle.downloadsHint}! Desinstale o original se necessário e toque em 'Instalar APK'."
            recordLog("Gerar APK Sem Root (${rule.appLabel})", msg, false)
            _feedback.value = UiFeedback(text = msg, isError = false)
        } finally {
            _progressText.value = null
        }
    }

    fun installNoRootBundle(packageName: String) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val bundle = _noRootBundles.value[packageName]
            ?: error("Gere o APK primeiro tocando em 'Gerar APK com Driver'.")
        withContext(Dispatchers.IO) {
            DriverInjectorEngine.installApksViaPackageInstaller(ctx, packageName, bundle.apkFiles)
        }
        showInfo("Abrindo instalador do Android para ${bundle.appLabel}...")
    }

    fun requestUninstallOriginal(packageName: String) {
        val ctx = getApplication<Application>().applicationContext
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
            showInfo("Confirme a desinstalação de $packageName e depois toque em '2. Instalar'.")
        } else {
            val err = "Não foi possível abrir o desinstalador para $packageName. Remova manualmente em Configurações > Apps."
            recordLog("Desinstalar ($packageName)", err, true)
            _feedback.value = UiFeedback(text = err, isError = true)
        }
    }

    fun copyAdbAngleCommand(packageName: String, enable: Boolean) {
        val ctx = getApplication<Application>().applicationContext
        val cmd = DriverInjectorEngine.buildAdbAngleCommand(packageName, enable)
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ADB ANGLE", cmd))
        showInfo("Comando ADB copiado! Cole no PC/Shizuku para ${if (enable) "ativar" else "desativar"} ANGLE.")
    }

    // ---------- Export Diagnostic Log ----------

    fun exportDiagnosticLog(onReady: (File, String) -> Unit) = runTask {
        val ctx = getApplication<Application>().applicationContext
        val report = withContext(Dispatchers.IO) {
            DriverInjectorEngine.buildDiagnosticReport(
                status = _systemStatus.value,
                drivers = _drivers.value,
                rules = _rules.value,
                patchedPackages = _patchedPackages.value,
                lastProbe = _probeResult.value,
                lastVerification = _verification.value,
                logs = _logs.value
            )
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
