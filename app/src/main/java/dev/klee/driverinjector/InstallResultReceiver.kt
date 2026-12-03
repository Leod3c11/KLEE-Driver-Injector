package dev.klee.driverinjector

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class InstallCallbackEvent(
    val id: Long = System.currentTimeMillis(),
    val packageName: String,
    val success: Boolean,
    val message: String,
    val signatureConflict: Boolean = false
)

class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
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
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                _events.value = InstallCallbackEvent(
                    packageName = pkg,
                    success = true,
                    message = "APK com driver instalado com sucesso para $pkg!"
                )
            }
            PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                _events.value = InstallCallbackEvent(
                    packageName = pkg,
                    success = false,
                    signatureConflict = true,
                    message = "Assinatura diferente do app original! Toque em 'Desinstalar Original' primeiro e depois em 'Instalar APK'."
                )
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                _events.value = InstallCallbackEvent(
                    packageName = pkg,
                    success = false,
                    message = "Instalação cancelada pelo usuário."
                )
            }
            else -> {
                _events.value = InstallCallbackEvent(
                    packageName = pkg,
                    success = false,
                    message = "Falha na instalação (código $status): ${rawMsg.ifBlank { "verifique permissão de fontes desconhecidas" }}"
                )
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "dev.klee.driverinjector.INSTALL_RESULT"
        const val EXTRA_TARGET_PKG = "target_pkg"

        private val _events = MutableStateFlow<InstallCallbackEvent?>(null)
        val events = _events.asStateFlow()

        fun clearEvent() {
            _events.value = null
        }
    }
}
