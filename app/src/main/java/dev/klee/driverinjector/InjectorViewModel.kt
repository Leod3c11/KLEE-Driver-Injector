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
    private val shizuku = ShizukuBridge(application.applicationContext)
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

    private val _installedEmbeddedStatus = MutableStateFlow<Map<String, dev.klee.driverinjector.patcher.ApkPatcherEngine.InstalledEmbeddedStatus>>(emptyMap())
    val installedEmbeddedStatus = _installedEmbeddedStatus.asStateFlow()

    private val _rootBackupPackages = MutableStateFlow<Set<String>>(emptySet())
    val rootBackupPackages = _rootBackupPackages.asStateFlow()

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
        shizuku.registerListeners()
        viewModelScope.launch {
            shizuku.status.collect { shz ->
                val cur = _systemStatus.value
                if (cur.shizukuAlive != shz.binderAlive || cur.shizukuGranted != shz.permissionGranted) {
                    refreshSystemStatusQuiet()
                }
            }
        }
        refreshAll()
    }

    override fun onCleared() {
        super.onCleared()
        _externalPreview.value?.stageDir?.deleteRecursively()
        shizuku.unregisterListeners()
    }

    fun isEffectiveRootMode(): Boolean = _systemStatus.value.hasRoot && !_forceNoRootMode.value

    fun isEffectiveShizukuMode(): Boolean = !isEffectiveRootMode() && _systemStatus.value.hasShizuku

    fun setForceNoRootMode(forceNoRoot: Boolean) {
        settingsStore.saveForceNoRootMode(forceNoRoot)
        _forceNoRootMode.value = forceNoRoot
        showInfo(
            if (forceNoRoot) "Modo Sem Root ativado (gera APK com driver embutido para instalar ou compartilhar)."
            else if (_systemStatus.value.hasRoot) "Modo Root automático ativado (1-toque & troca instantânea)."
            else if (_systemStatus.value.hasShizuku) "Modo Shizuku ativo (ANGLE 1-toque, install silencioso e logcat)."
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

    fun requestShizukuPermission() {
        val ok = shizuku.requestPermission()
        if (!ok) {
            _feedback.value = UiFeedback(
                text = "Shizuku não está rodando. Abra o app Shizuku, inicie o serviço via Depuração sem fio e volte aqui.",
                isError = true
            )
        } else {
            showInfo("Solicitando permissão ao Shizuku...")
        }
    }

    fun recheckRoot() = runTask {
        val ctx = getApplication<Application>().applicationContext
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell, shizuku) }
        _systemStatus.value = status
        refreshPatchedStatesInternal(ctx)
        val msg = when {
            status.hasRoot -> "Root detectado! ${status.rootDetail}"
            status.hasShizuku -> "Shizuku conectado (uid=${status.shizukuUid})! ANGLE 1-toque, install silencioso e logcat ativos."
            status.shizukuAlive -> "Shizuku detectado — toque em 'Autorizar Shizuku' para ativar recursos avançados sem Root."
            else -> "Root/Shizuku não detectados. Conceda Root no KernelSU/Magisk ou inicie o Shizuku."
        }
        recordLog("Revalidar Root/Shizuku", msg, !status.hasRoot && !status.hasShizuku)
        _feedback.value = UiFeedback(text = msg, isError = !status.hasRoot && !status.hasShizuku)
    }

    private fun refreshSystemStatusQuiet() = runQuietTask {
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell, shizuku) }
        _systemStatus.value = status
    }

    fun refreshOnResume() = runQuietTask {
        val ctx = getApplication<Application>().applicationContext
        val prev = _systemStatus.value
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell, shizuku) }
        _systemStatus.value = status
        if (!prev.hasRoot && status.hasRoot) {
            recordLog("Detectar Root", "Root concedido: ${status.rootDetail}", false)
            showInfo("Root detectado! Modo 1-toque ativado.")
        } else if (!prev.hasShizuku && status.hasShizuku && !status.hasRoot) {
            recordLog("Detectar Shizuku", status.rootDetail, false)
            showInfo("Shizuku autorizado! ANGLE 1-toque e instalação silenciosa ativados.")
        }
        refreshPatchedStatesInternal(ctx)
    }

    fun refreshAll() = runQuietTask {
        val ctx = getApplication<Application>().applicationContext
        val status = withContext(Dispatchers.IO) { DriverInjectorEngine.inspectSystem(shell, shizuku) }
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
        val (installed, patched, embedded) = withContext(Dispatchers.IO) {
            Triple(
                DriverInjectorEngine.detectInstalledPackages(ctx, pkgs),
                DriverInjectorEngine.detectPatchedPackages(ctx, pkgs, shell),
                DriverInjectorEngine.inspectInstalledEmbeddedConfigs(ctx, pkgs)
            )
        }
        _installedRulePackages.value = installed
        _patchedPackages.value = patched
        _installedEmbeddedStatus.value = embedded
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
        val updated = (_rules.value.filterNot { it.packageName == rule.packageName } + rule)
            .sortedBy { it.appLabel.lowercase() }
        settingsStore.saveRules(updated)
        _rules.value = updated

        val angleNote = if (isEffectiveRootMode() || _systemStatus.value.hasShizuku) {
            withContext(Dispatchers.IO) { DriverInjectorEngine.applyAnglePrivileged(rule.packageName, rule.forceVulkanAngle, shell, shizuku) }
        } else {
            if (rule.forceVulkanAngle) "ANGLE: use 'ADB ANGLE' ou Shizuku" else "ANGLE OFF"
        }

        // If already patched in Root Mode, immediately re-stage updated driver & env vars (<200ms)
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
            val angleTip = if (rule.forceVulkanAngle && !_systemStatus.value.hasShizuku) {
                " (ANGLE sem Root/Shizuku requer tocar em 'ADB ANGLE'.)"
            } else ""
            showInfo("Regra salva! No Modo Sem Root, toque em 'Gerar APK' e depois em 'Instalar' para aplicar no app.$angleTip")
        }
    }

    fun deleteRule(packageName: String) = runTask {
        val removed = _rules.value.firstOrNull { it.packageName == packageName }
        val updated = _rules.value.filterNot { it.packageName == packageName }
        settingsStore.saveRules(updated)
        _rules.value = updated
        if (removed?.forceVulkanAngle == true && (shell.rootCheck() || shizuku.isReady())) {
            withContext(Dispatchers.IO) { DriverInjectorEngine.applyAnglePrivileged(packageName, false, shell, shizuku) }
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
                DriverInjectorEngine.applyAnglePrivileged(rule.packageName, rule.forceVulkanAngle, shell, shizuku)
            }
            if (_patchedPackages.value.contains(rule.packageName)) {
                val stageRes = withContext(Dispatchers.IO) {
                    DriverInjectorEngine.stageDriverConfigRoot(rule.packageName, driver, rule.envVars, shell)
                }
                recordLog("Configurar Driver (${rule.appLabel})", stageRes, !stageRes.startsWith("OK"))
                if (!stageRes.startsWith("OK")) error(stageRes)
            }
            val launchRes = withContext(Dispatchers.IO) { DriverInjectorEngine.launchAppClean(ctx, rule.packageName, shell, shizuku) }
            val isErr = !launchRes.startsWith("OK")
            val envTag = if (rule.envVars.isNotEmpty()) " + ${rule.envVars.size} env" else ""
            val msg = "${rule.appLabel} aberto (${driver?.name ?: "Padrão do Sistema"}$envTag${if (rule.forceVulkanAngle) " + ANGLE" else ""})"
            recordLog("Lançar ${rule.appLabel}", "$msg | $angleRes | $launchRes", isErr)
            _feedback.value = UiFeedback(text = if (isErr) launchRes else msg, isError = isErr)
            if (!isErr) startPostLaunchVerification(rule, driver)
        } else if (_systemStatus.value.hasShizuku) {
            val angleRes = withContext(Dispatchers.IO) {
                DriverInjectorEngine.applyAnglePrivileged(rule.packageName, rule.forceVulkanAngle, shell, shizuku)
            }
            val launchRes = withContext(Dispatchers.IO) { DriverInjectorEngine.launchAppClean(ctx, rule.packageName, shell, shizuku) }
            val isErr = !launchRes.startsWith("OK")
            val msg = "${rule.appLabel} aberto via Shizuku (${driver?.name ?: "Padrão do Sistema"}${if (rule.forceVulkanAngle) " + ANGLE" else ""})"
            recordLog("Lançar ${rule.appLabel}", "$msg | $angleRes | $launchRes", isErr)
            _feedback.value = UiFeedback(text = if (isErr) launchRes else msg, isError = isErr)
            if (!isErr) startPostLaunchVerification(rule, driver)
        } else {
            val launchRes = withContext(Dispatchers.IO) { DriverInjectorEngine.launchAppClean(ctx, rule.packageName, shell, shizuku) }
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
                    DriverInjectorEngine.verifyAppDriver(rule.packageName, rule.appLabel, driver, shell, shizuku)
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
            DriverInjectorEngine.verifyAppDriver(rule.packageName, rule.appLabel, driver, shell, shizuku)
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

    // ---------- No-Root / Shizuku Mode: Build Embedded APK + Install ----------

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
            val installHint = if (_systemStatus.value.hasShizuku) {
                "Toque em 'Instalar (Shizuku · 1 Toque)' para instalar automaticamente!"
            } else {
                "Desinstale o original se necessário e toque em '2. Instalar'."
            }
            val msg = "APK gerado (${bundle.apkFiles.size} arquivo(s)$envHint$sigHint) em ${bundle.downloadsHint}! $installHint"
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
        installBundleInternal(ctx, bundle, preferPrivileged = _systemStatus.value.hasShizuku || isEffectiveRootMode())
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
        sig: dev.klee.driverinjector.patcher.OriginalSignatureInfo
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
        installBundleInternal(ctx, bundle, preferPrivileged = _systemStatus.value.hasRoot || _systemStatus.value.hasShizuku)
    }

    fun dismissExternalBundle() {
        _externalBundle.value = null
    }

    private suspend fun installBundleInternal(
        ctx: Context,
        bundle: NoRootPatchedBundle,
        preferPrivileged: Boolean
    ) {
        if (preferPrivileged && (shell.rootCheck() || shizuku.isReady())) {
            try {
                _progressText.value = "Instalando ${bundle.appLabel} (${bundle.apkFiles.size} APK(s))..."
                val needsUninstall = _installedRulePackages.value.contains(bundle.packageName) &&
                    !_patchedPackages.value.contains(bundle.packageName)
                val res = withContext(Dispatchers.IO) {
                    DriverInjectorEngine.installApksViaPrivileged(
                        packageName = bundle.packageName,
                        apkFiles = bundle.apkFiles,
                        uninstallFirst = needsUninstall || bundle.fromExternalFile,
                        shell = shell,
                        shizuku = shizuku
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

    fun applyAngleNow(rule: AppDriverRule) = runTask {
        val res = withContext(Dispatchers.IO) {
            DriverInjectorEngine.applyAnglePrivileged(rule.packageName, rule.forceVulkanAngle, shell, shizuku)
        }
        val isErr = !res.startsWith("OK")
        recordLog("ANGLE (${rule.appLabel})", res, isErr)
        _feedback.value = UiFeedback(text = res, isError = isErr)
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
