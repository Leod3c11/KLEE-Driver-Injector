package dev.klee.driverinjector

import android.os.Process
import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged ADB shell process (uid=2000, or uid=0 if Shizuku runs via root).
 * Provides ANGLE toggling, silent split APK installation via `pm`, and live logcat verification without root.
 */
@Keep
class KleeShizukuShellService : IKleeShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun runCommand(command: String): String {
        return try {
            val proc = ProcessBuilder("/system/bin/sh", "-c", command).start()
            val stdout = mutableListOf<String>()
            val stderr = mutableListOf<String>()

            val errThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream)).use { br ->
                        var line: String?
                        while (br.readLine().also { line = it } != null) {
                            stderr.add(line ?: "")
                        }
                    }
                }
            }
            errThread.start()

            BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    stdout.add(line ?: "")
                }
            }
            errThread.join(5000)
            val code = proc.waitFor()

            JSONObject().apply {
                put("code", code)
                put("out", JSONArray(stdout))
                put("err", JSONArray(stderr))
            }.toString()
        } catch (t: Throwable) {
            JSONObject().apply {
                put("code", -1)
                put("out", JSONArray())
                put("err", JSONArray(listOf(t.message ?: t.javaClass.simpleName)))
            }.toString()
        }
    }
}
