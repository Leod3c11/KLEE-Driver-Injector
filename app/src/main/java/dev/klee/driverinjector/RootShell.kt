package dev.klee.driverinjector

import com.topjohnwu.superuser.Shell

data class ShellOutput(
    val success: Boolean,
    val code: Int,
    val stdout: List<String>,
    val stderr: List<String>
) {
    fun combinedOutput(): String = (stdout + stderr).joinToString("\n").trim()
}

class RootShell {

    @Volatile
    private var cachedRoot: Boolean? = null

    fun rootCheck(forceRefresh: Boolean = false): Boolean {
        if (!forceRefresh) {
            cachedRoot?.let { return it }
        }
        val ok = try {
            if (forceRefresh) {
                val existing = Shell.getCachedShell()
                if (existing != null && !existing.isRoot) {
                    runCatching { existing.close() }
                }
            }
            val shell = Shell.getShell()
            shell.isRoot
        } catch (_: Throwable) {
            false
        }
        cachedRoot = ok
        return ok
    }

    fun runRoot(command: String): ShellOutput {
        if (!rootCheck()) {
            return ShellOutput(false, -1, emptyList(), listOf("Sem acesso Root"))
        }
        return try {
            val out = mutableListOf<String>()
            val err = mutableListOf<String>()
            val res = Shell.cmd(command).to(out, err).exec()
            ShellOutput(res.isSuccess, res.code, out, err)
        } catch (t: Throwable) {
            ShellOutput(false, -1, emptyList(), listOf(t.message ?: t.javaClass.simpleName))
        }
    }

    fun runReadOnly(command: String): ShellOutput = runRoot(command)
}
