package dev.klee.driverinjector

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

data class InstallCallbackEvent(
    val id: Long = System.currentTimeMillis(),
    val packageName: String,
    val isUninstall: Boolean = false,
    val success: Boolean,
    val message: String,
    val signatureConflict: Boolean = false
)

data class PendingInstallerConfirm(
    val id: Long = System.currentTimeMillis(),
    val intent: Intent
)

class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val isUninstall = intent.action == ACTION_UNINSTALL_RESULT
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val pkg = intent.getStringExtra(EXTRA_TARGET_PKG).orEmpty()
        val rawMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    if (isMainActivityForeground.get()) {
                        // Launch from foreground MainActivity to avoid Android 14/15/16 BAL restrictions
                        _pendingConfirm.value = PendingInstallerConfirm(intent = confirmIntent)
                    } else {
                        confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(confirmIntent) }
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                _events.value = InstallCallbackEvent(
                    packageName = pkg,
                    isUninstall = isUninstall,
                    success = true,
                    message = if (isUninstall) {
                        "App original ($pkg) desinstalado! Agora toque em '2. Instalar' para instalar o APK com driver."
                    } else {
                        "APK com driver instalado com sucesso para $pkg!"
                    }
                )
            }
            PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                _events.value = InstallCallbackEvent(
                    packageName = pkg,
                    isUninstall = isUninstall,
                    success = false,
                    signatureConflict = true,
                    message = "Assinatura diferente do app original! Toque em '1. Desinstalar' primeiro e depois em '2. Instalar'."
                )
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                _events.value = InstallCallbackEvent(
                    packageName = pkg,
                    isUninstall = isUninstall,
                    success = false,
                    message = if (isUninstall) "Desinstalação cancelada pelo usuário." else "Instalação cancelada pelo usuário."
                )
            }
            else -> {
                _events.value = InstallCallbackEvent(
                    packageName = pkg,
                    isUninstall = isUninstall,
                    success = false,
                    message = if (isUninstall) {
                        "Falha ao desinstalar (código $status): ${rawMsg.ifBlank { "tente remover manualmente nas Configurações do Android" }}"
                    } else {
                        "Falha na instalação (código $status): ${rawMsg.ifBlank { "verifique permissão de fontes desconhecidas" }}"
                    }
                )
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "dev.klee.driverinjector.INSTALL_RESULT"
        const val ACTION_UNINSTALL_RESULT = "dev.klee.driverinjector.UNINSTALL_RESULT"
        const val EXTRA_TARGET_PKG = "target_pkg"

        val isMainActivityForeground = AtomicBoolean(false)

        private val _events = MutableStateFlow<InstallCallbackEvent?>(null)
        val events = _events.asStateFlow()

        private val _pendingConfirm = MutableStateFlow<PendingInstallerConfirm?>(null)
        val pendingConfirm = _pendingConfirm.asStateFlow()

        fun clearEvent() {
            _events.value = null
        }

        fun clearPendingConfirm() {
            _pendingConfirm.value = null
        }
    }
}
