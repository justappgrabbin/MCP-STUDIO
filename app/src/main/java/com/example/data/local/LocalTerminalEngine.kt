package com.example.data.local

import android.content.Context
import com.example.domain.model.LocalWorkspaceFile
import com.example.domain.model.TerminalOutputLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Isolated real runtime shell & local workspace file manager scoped under `filesDir/workspaces/<projectId>`.
 * Executes real OS commands via ProcessBuilder (never simulated output), enforces path confinement,
 * tracks active processes, and supports immediate process termination.
 */
class LocalTerminalEngine(context: Context) {
    private val workspacesRoot = File(context.applicationContext.filesDir, "workspaces").apply {
        mkdirs()
    }
    private val lineIdCounter = AtomicLong(1L)

    @Volatile
    private var activeProcess: Process? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    fun getProjectRoot(projectId: String): File {
        val safeId = projectId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "default" }
        return File(workspacesRoot, safeId).apply { mkdirs() }
    }

    fun resolveSafePath(projectId: String, relativePath: String): File {
        val root = getProjectRoot(projectId)
        val cleanRel = relativePath.trim().trimStart('/')
        val target = if (cleanRel.isBlank()) root else File(root, cleanRel)
        val rootCanonical = root.canonicalPath
        val targetCanonical = target.canonicalPath
        require(targetCanonical == rootCanonical || targetCanonical.startsWith(rootCanonical + File.separator)) {
            "Path escapes isolated project workspace: $relativePath"
        }
        return target
    }

    fun listWorkspaceFiles(projectId: String): List<LocalWorkspaceFile> {
        val root = getProjectRoot(projectId)
        val rootPath = root.canonicalPath
        return root.walkTopDown()
            .filter { it != root }
            .map { file ->
                val rel = file.canonicalPath.removePrefix(rootPath).trimStart(File.separatorChar)
                LocalWorkspaceFile(
                    relativePath = rel,
                    isDirectory = file.isDirectory,
                    sizeBytes = if (file.isFile) file.length() else 0L,
                    lastModifiedMs = file.lastModified()
                )
            }
            .sortedWith(compareBy<LocalWorkspaceFile> { !it.isDirectory }.thenBy { it.relativePath })
            .toList()
    }

    fun writeWorkspaceFile(projectId: String, relativePath: String, content: String) {
        val file = resolveSafePath(projectId, relativePath)
        file.parentFile?.mkdirs()
        file.writeText(content, StandardCharsets.UTF_8)
    }

    fun readWorkspaceFile(projectId: String, relativePath: String): String {
        val file = resolveSafePath(projectId, relativePath)
        if (!file.exists() || !file.isFile) return ""
        return file.readText(StandardCharsets.UTF_8)
    }

    fun isDestructiveCommand(command: String): Boolean {
        val normalized = command.lowercase()
        val dangerous = listOf(
            "rm -rf", "rm -fr", "mkfs", "dd if=", ":(){", "chmod 777",
            "curl ", "wget ", "shutdown", "reboot", "su ", "kill -9"
        )
        return dangerous.any { it in normalized }
    }

    fun executeCommandStream(
        projectId: String,
        command: String,
        extraEnv: Map<String, String> = emptyMap(),
        timeoutSeconds: Long = 30L
    ): Flow<TerminalOutputLine> = flow {
        val root = getProjectRoot(projectId)
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return@flow

        emit(nextLine("$ $trimmed", isStderr = false))
        _isRunning.value = true

        var process: Process? = null
        try {
            val pb = ProcessBuilder("/system/bin/sh", "-c", trimmed)
                .directory(root)
                .redirectErrorStream(false)

            val env = pb.environment()
            env["HOME"] = root.absolutePath
            env["PWD"] = root.absolutePath
            env["STUDIO_WORKSPACE"] = root.absolutePath
            env["TERM"] = "xterm-256color"
            extraEnv.forEach { (k, v) ->
                if (k.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$"))) {
                    env[k] = v
                }
            }

            process = pb.start()
            activeProcess = process

            val stdoutReader = BufferedReader(InputStreamReader(process.inputStream))
            val stderrReader = BufferedReader(InputStreamReader(process.errorStream))

            var line: String?
            while (stdoutReader.readLine().also { line = it } != null) {
                emit(nextLine(line!!, isStderr = false))
            }
            while (stderrReader.readLine().also { line = it } != null) {
                emit(nextLine(line!!, isStderr = true))
            }

            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                emit(nextLine("[process killed: exceeded ${timeoutSeconds}s timeout]", isStderr = true))
            } else {
                emit(nextLine("[exit code ${process.exitValue()}]", isStderr = process.exitValue() != 0))
            }
        } catch (e: CancellationException) {
            process?.destroyForcibly()
            throw e
        } catch (e: Exception) {
            emit(nextLine("Execution error: ${e.message ?: e.javaClass.simpleName}", isStderr = true))
        } finally {
            if (activeProcess == process) activeProcess = null
            _isRunning.value = false
        }
    }.flowOn(Dispatchers.IO)

    fun terminateActiveProcess() {
        activeProcess?.let { proc ->
            proc.destroy()
            if (proc.isAlive) proc.destroyForcibly()
        }
        activeProcess = null
        _isRunning.value = false
    }

    private fun nextLine(text: String, isStderr: Boolean) = TerminalOutputLine(
        id = lineIdCounter.getAndIncrement(),
        text = text,
        isStderr = isStderr
    )

    companion object {
        fun computeUnifiedDiff(filePath: String, original: String, updated: String): String {
            val oldLines = original.lines()
            val newLines = updated.lines()
            val sb = StringBuilder()
            sb.appendLine("--- a/$filePath")
            sb.appendLine("+++ b/$filePath")
            val max = maxOf(oldLines.size, newLines.size)
            for (i in 0 until max) {
                val o = oldLines.getOrNull(i)
                val n = newLines.getOrNull(i)
                when {
                    o == n && o != null -> sb.appendLine("  $o")
                    o != null && n == null -> sb.appendLine("- $o")
                    o == null && n != null -> sb.appendLine("+ $n")
                    o != null && n != null -> {
                        sb.appendLine("- $o")
                        sb.appendLine("+ $n")
                    }
                }
            }
            return sb.toString()
        }
    }
}
