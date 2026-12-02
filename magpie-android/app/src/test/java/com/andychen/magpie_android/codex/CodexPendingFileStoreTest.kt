package com.andychen.magpie_android.codex

import com.andychen.magpie.shared.codex.CodexPendingSend
import com.andychen.magpie.shared.codex.CodexSendPhase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class CodexPendingFileStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun keepsOneFollowUpAcrossInstancesAndReportsAnUnreadableRecord() = runBlocking {
        val directory = folder.newFolder()
        val pending = CodexPendingSend(
            "a3f1c2d4-0000-4000-8000-000000000001", "01a2170a-064d-7d82-8f33-92850da324de",
            "多行 \"追问\"\n第二行 🙂", 1_795_682_862_000, CodexSendPhase.DELIVERY_UNKNOWN
        )
        assertNull(CodexPendingFileStore(directory).load())

        CodexPendingFileStore(directory).save(pending)
        assertEquals(pending, CodexPendingFileStore(directory).load())
        CodexPendingFileStore(directory).save(pending.copy(phase = CodexSendPhase.RUNNING))
        assertEquals(CodexSendPhase.RUNNING, CodexPendingFileStore(directory).load()?.phase)
        assertEquals(listOf("codex-pending-send"), directory.list()?.toList())

        File(directory, "codex-pending-send").writeText("{\"v\":2}")
        assertTrue(runCatching { CodexPendingFileStore(directory).load() }.exceptionOrNull() is IOException)

        CodexPendingFileStore(directory).clear()
        CodexPendingFileStore(directory).clear()
        assertNull(CodexPendingFileStore(directory).load())
    }
}
