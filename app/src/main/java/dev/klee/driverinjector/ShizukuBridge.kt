package dev.klee.driverinjector

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class ShizukuStatus(
    val binderAlive: Boolean = false,
    val permissionGranted: Boolean = false,
    val shellUid: Int = -1
) {
    val isReady: Boolean get() = binderAlive && permissionGranted
}

/**
 * Safe bridge to Shizuku (v13+) for Rootless Power Mode:
 * - 1-tap ANGLE toggle (`settings put global`) without PC
 * - Silent single/split APK install & uninstall via `pm`
 * - Live `pidof` + `logcat` verification without Root
 */
class ShizukuBridge(private val context: Context) {

    private val _status = MutableStateFlow(ShizukuStatus())
    val status = _status.asStateFlow()

    @Volatile
    private var shellService: IKleeShellService? = null

    private var activeLatch: CountDownLatch? = null
    private val lock = Any()
    private var listenersRegistered = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, KleeShizukuShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .debuggable(true)
            .version(1)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val iface = service?.let { IKleeShellService.Stub.asInterface(it) }
            shellService = iface
            val uid = runCatching { iface?.uid ?: -1 }.getOrDefault(-1)
            _status.value = _status.value.copy(shellUid = uid)
            activeLatch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            _status.value = _status.value.copy(shellUid = -1)
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        _status.value = ShizukuStatus(binderAlive = false, permissionGranted = false, shellUid = -1)
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_CODE_SHIZUKU) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            _status.value = _status.value.copy(
                binderAlive = isBinderAliveSafe(),
                permissionGranted = granted
            )
        }
    }

    fun registerListeners() {
        if (listenersRegistered) return
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
            listenersRegistered = true
        }
        refreshStatus()
    }

    fun unregisterListeners() {
        if (!listenersRegistered) return
        runCatching {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionListener)
            if (shellService != null) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            }
        }
        shellService = null
        listenersRegistered = false
    }

    fun refreshStatus(): ShizukuStatus {
        val alive = isBinderAliveSafe()
        val granted = if (alive) isPermissionGrantedSafe() else false
        val uid = if (alive && granted) {
            runCatching { shellService?.uid ?: Shizuku.getUid() }.getOrDefault(-1)
        } else -1
        val st = ShizukuStatus(binderAlive = alive, permissionGranted = granted, shellUid = uid)
        _status.value = st
        return st
    }

    fun requestPermission(): Boolean {
        if (!isBinderAliveSafe()) return false
        return runCatching {
            if (Shizuku.isPreV11()) return false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                refreshStatus()
                return true
            }
            Shizuku.requestPermission(REQ_CODE_SHIZUKU)
            true
        }.getOrDefault(false)
    }

    fun isReady(): Boolean = refreshStatus().isReady

    private fun ensureBoundService(): IKleeShellService? {
        shellService?.let { svc ->
            if (runCatching { svc.asBinder().isBinderAlive }.getOrDefault(false)) {
                return svc
            }
            shellService = null
        }
        if (!isReady()) return null
        synchronized(lock) {
            shellService?.let { svc ->
                if (runCatching { svc.asBinder().isBinderAlive }.getOrDefault(false)) {
                    return svc
                }
            }
            val latch = CountDownLatch(1)
            activeLatch = latch
            runCatching {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            }.onFailure {
                activeLatch = null
                return null
            }
            runCatching { latch.await(4500, TimeUnit.MILLISECONDS) }
            activeLatch = null
            return shellService
        }
    }

    fun runCommand(command: String): ShellOutput {
        val svc = ensureBoundService()
            ?: return ShellOutput(false, -1, emptyList(), listOf("Serviço Shizuku indisponível (verifique se o Shizuku está rodando e autorizado)."))
        return try {
            val raw = svc.runCommand(command)
            val json = JSONObject(raw)
            val code = json.optInt("code", -1)
            val outArr = json.optJSONArray("out")
            val errArr = json.optJSONArray("err")
            val outList = buildList {
                if (outArr != null) {
                    for (i in 0 until outArr.length()) add(outArr.optString(i, ""))
                }
            }
            val errList = buildList {
                if (errArr != null) {
                    for (i in 0 until errArr.length()) add(errArr.optString(i, ""))
                }
            }
            ShellOutput(code == 0, code, outList, errList)
        } catch (t: Throwable) {
            shellService = null
            ShellOutput(false, -1, emptyList(), listOf(t.message ?: t.javaClass.simpleName))
        }
    }

    private fun isBinderAliveSafe(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    private fun isPermissionGrantedSafe(): Boolean = runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    companion object {
        private const val REQ_CODE_SHIZUKU = 9417
    }
}
