package com.andychen.magpie_android.codex

import com.andychen.magpie.shared.codex.CodexPendingSend
import com.andychen.magpie.shared.codex.CodexPendingStore
import com.andychen.magpie.shared.codex.decodeCodexPendingSend
import com.andychen.magpie.shared.codex.encode
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Keeps the one open follow-up of one Mac and device identity in the app's
 * no-backup directory. The Mac looks a follow-up up by the device that sent it,
 * so a record never moves to another Mac or another device identity.
 *
 * Builds before this one kept a single `codex-pending-send` without saying
 * which Mac or device wrote it. That file stays where it is. While it exists
 * every owner reports its record as unreadable, so nothing new is sent until
 * the person checks the original Mac and removes it.
 */
internal class CodexPendingFileStore(private val directory: File, ownerKey: String) : CodexPendingStore {
    private val folder = File(directory, FOLDER)
    private val file = File(folder, ownerKey)
    private val staging = File(folder, "$ownerKey.tmp")
    private val legacy = File(directory, LEGACY_FILE)

    override suspend fun load(): CodexPendingSend? = withContext(Dispatchers.IO) {
        if (legacy.exists()) throw LegacyCodexPendingRecord()
        if (!file.exists()) return@withContext null
        // An unreadable record may hide a follow-up that was sent, so it is reported.
        decodeCodexPendingSend(file.readText()) ?: throw IOException("Unreadable follow-up record")
    }

    override suspend fun save(pending: CodexPendingSend) = withContext(Dispatchers.IO) {
        if (legacy.exists()) throw LegacyCodexPendingRecord()
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("No follow-up folder")
        FileOutputStream(staging).use { stream ->
            stream.write(pending.encode().encodeToByteArray())
            stream.fd.sync()
        }
        Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Unit
    }

    /**
     * Removes this owner's record. The controller only clears while it holds no
     * readable record of its own when the person removes an unreadable one, so
     * that is also when an unattributed record from an earlier build goes.
     */
    override suspend fun clear() = withContext(Dispatchers.IO) {
        Files.deleteIfExists(file.toPath())
        Files.deleteIfExists(legacy.toPath())
        Unit
    }

    companion object {
        const val FOLDER = "codex-pending"
        const val LEGACY_FILE = "codex-pending-send"

        /** The unattributed record from an earlier build, if one is still waiting to be checked. */
        fun legacyRecord(directory: File): CodexPendingSend? =
            File(directory, LEGACY_FILE).takeIf { it.exists() }?.let { runCatching { decodeCodexPendingSend(it.readText()) }.getOrNull() }
    }
}

/** An earlier build left a follow-up record that no Mac or device identity can be matched to. */
internal class LegacyCodexPendingRecord : IOException("Follow-up record from an earlier build")
