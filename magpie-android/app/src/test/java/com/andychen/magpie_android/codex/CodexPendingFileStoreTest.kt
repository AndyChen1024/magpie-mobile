package com.andychen.magpie_android.codex

import com.andychen.magpie.shared.codex.CodexPendingSend
import com.andychen.magpie.shared.codex.CodexSendPhase
import com.andychen.magpie.shared.codex.encode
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

    private val pending = CodexPendingSend(
        "a3f1c2d4-0000-4000-8000-000000000001", "01a2170a-064d-7d82-8f33-92850da324de",
        "多行 \"追问\"\n第二行 🙂", 1_795_682_862_000, CodexSendPhase.DELIVERY_UNKNOWN
    )

    @Test
    fun eachMacAndDeviceKeepsItsOwnFollowUpAndAnUnreadableOneIsReported() = runBlocking {
        val directory = folder.newFolder()
        assertNull(CodexPendingFileStore(directory, "owner-a").load())

        CodexPendingFileStore(directory, "owner-a").save(pending)
        assertEquals(pending, CodexPendingFileStore(directory, "owner-a").load())
        // Another Mac, or the same Mac with a rebuilt device identity, never sees it.
        assertNull(CodexPendingFileStore(directory, "owner-b").load())
        CodexPendingFileStore(directory, "owner-a").save(pending.copy(phase = CodexSendPhase.RUNNING))
        assertEquals(CodexSendPhase.RUNNING, CodexPendingFileStore(directory, "owner-a").load()?.phase)
        assertEquals(listOf("owner-a"), File(directory, CodexPendingFileStore.FOLDER).list()?.toList())

        File(directory, "${CodexPendingFileStore.FOLDER}/owner-a").writeText("{\"v\":2}")
        assertTrue(runCatching { CodexPendingFileStore(directory, "owner-a").load() }.exceptionOrNull() is IOException)
        assertNull(CodexPendingFileStore(directory, "owner-b").load())

        CodexPendingFileStore(directory, "owner-a").clear()
        CodexPendingFileStore(directory, "owner-a").clear()
        assertNull(CodexPendingFileStore(directory, "owner-a").load())
    }

    @Test
    fun aRecordFromAnEarlierBuildIsKeptForEveryOwnerUntilItIsRemoved() = runBlocking {
        val directory = folder.newFolder()
        val legacy = File(directory, CodexPendingFileStore.LEGACY_FILE)
        legacy.writeText(pending.encode())

        // No Mac or device can claim it, so every owner reports it and nothing is written over it.
        for (owner in listOf("owner-a", "owner-b")) {
            val store = CodexPendingFileStore(directory, owner)
            assertTrue(runCatching { store.load() }.exceptionOrNull() is LegacyCodexPendingRecord)
            assertTrue(runCatching { store.save(pending.copy(operationId = "b3f1c2d4-0000-4000-8000-000000000002")) }
                .exceptionOrNull() is LegacyCodexPendingRecord)
        }
        assertEquals(pending.encode(), legacy.readText())
        assertEquals(pending, CodexPendingFileStore.legacyRecord(directory))
        assertTrue(File(directory, CodexPendingFileStore.FOLDER).list().isNullOrEmpty())

        // Removing it is the person's explicit choice after checking the original Mac.
        CodexPendingFileStore(directory, "owner-a").clear()
        assertTrue(!legacy.exists())
        assertNull(CodexPendingFileStore(directory, "owner-a").load())
        assertNull(CodexPendingFileStore(directory, "owner-b").load())
    }
}
