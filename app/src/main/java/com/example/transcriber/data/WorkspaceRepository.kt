package com.example.transcriber.data

import android.content.Context
import com.example.transcriber.crypto.WorkspaceCrypto
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class WorkspaceRepository(context: Context) {
    private val appContext = context.applicationContext
    private val workspaceDir = File(appContext.filesDir, "workspace").apply { mkdirs() }
    private val exportsDir = File(appContext.filesDir, "exports").apply { mkdirs() }
    private val workspaceFile = File(workspaceDir, WORKSPACE_FILE_NAME)

    fun hasSavedWorkspace(): Boolean = workspaceFile.isFile && workspaceFile.length() > 0L

    fun loadWorkspace(passphrase: CharArray): String {
        if (!hasSavedWorkspace()) return ""
        val encrypted = workspaceFile.readText(StandardCharsets.UTF_8)
        return WorkspaceCrypto.decrypt(encrypted, passphrase)
    }

    fun saveWorkspace(text: String, passphrase: CharArray) {
        val encrypted = WorkspaceCrypto.encrypt(text, passphrase)
        writeAtomically(workspaceFile, encrypted)
    }

    fun createEncryptedExportFile(text: String, passphrase: CharArray): File {
        cleanupOldExports()
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val exportFile = File(exportsDir, "transcript_$timestamp.trb.enc")
        val encrypted = WorkspaceCrypto.encrypt(text, passphrase)
        writeAtomically(exportFile, encrypted)
        return exportFile
    }

    fun clearSavedWorkspace() {
        if (workspaceFile.exists()) {
            workspaceFile.delete()
        }
    }

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tempFile = File(target.parentFile, "${target.name}.tmp")
        tempFile.writeText(content, StandardCharsets.UTF_8)
        if (!tempFile.renameTo(target)) {
            target.writeText(content, StandardCharsets.UTF_8)
            tempFile.delete()
        }
    }

    private fun cleanupOldExports(keepLatest: Int = 5) {
        val files = exportsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".trb.enc") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(keepLatest).forEach { it.delete() }
    }

    companion object {
        const val WORKSPACE_FILE_NAME = "workspace.trb.enc"
    }
}
