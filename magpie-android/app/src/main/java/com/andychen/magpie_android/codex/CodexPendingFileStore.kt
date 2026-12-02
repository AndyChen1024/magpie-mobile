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

/** Keeps the one open follow-up in the app's no-backup directory. */
internal class CodexPendingFileStore(directory: File) : CodexPendingStore {
    private val file = File(directory, "codex-pending-send")
    private val staging = File(directory, "codex-pending-send.tmp")

    override suspend fun load(): CodexPendingSend? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        // An unreadable record may hide a follow-up that was sent, so it is reported.
        decodeCodexPendingSend(file.readText()) ?: throw IOException("Unreadable follow-up record")
    }

    override suspend fun save(pending: CodexPendingSend) = withContext(Dispatchers.IO) {
        FileOutputStream(staging).use { stream ->
            stream.write(pending.encode().encodeToByteArray())
            stream.fd.sync()
        }
        Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Unit
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        Files.deleteIfExists(file.toPath())
        Unit
    }
}
