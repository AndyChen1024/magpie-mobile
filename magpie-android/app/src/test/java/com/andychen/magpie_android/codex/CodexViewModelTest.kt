package com.andychen.magpie_android.codex

import androidx.lifecycle.viewModelScope
import com.andychen.magpie.shared.codex.CodexLink
import com.andychen.magpie.shared.codex.CodexLinkAttachment
import com.andychen.magpie.shared.codex.CodexLinkListener
import com.andychen.magpie.shared.codex.CodexPendingSend
import com.andychen.magpie.shared.codex.CodexPendingStore
import com.andychen.magpie.shared.codex.CodexPhase
import com.andychen.magpie_android.phone.PhoneConnectionViewModel
import com.andychen.magpie_android.phone.PhoneIdentity
import com.andychen.magpie_android.phone.PhoneOffer
import com.andychen.magpie_android.phone.PhoneOwner
import com.andychen.magpie_android.phone.PhoneProfile
import com.andychen.magpie_android.phone.PhoneStatus
import com.andychen.magpie_android.phone.standardBase64
import com.andychen.magpie_android.phone.until
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import java.security.SecureRandom
import java.util.concurrent.Executors

private const val THREAD_A = "01a2170a-064d-7d82-8f33-92850da324de"
private const val THREAD_B = "01a2170a-6f81-7961-824d-e03cb3c3db86"
private const val SLOW = "01a2170a-0000-7000-8000-000000000001"

@OptIn(ExperimentalCoroutinesApi::class)
class CodexViewModelTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val memory = InMemoryThreadMemory()
    private val links = ArrayList<ScriptedMac>()
    private val h1 = PhoneOwner.of(PhoneProfile(offer("mac-1"), PhoneIdentity.generate()))
    private val h2 = PhoneOwner.of(PhoneProfile(offer("mac-2"), PhoneIdentity.generate()))

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        main.close()
    }

    @Test
    fun aSessionIsRememberedOnlyOnceReadBackAndOnlyAnExplicitMissForgetsIt() = withModel { model ->
        onMain { model.bind(h1) }
        until { model.state.value?.state?.sessions?.phase == CodexPhase.READY }
        open(model, THREAD_A)
        until { model.state.value?.state?.history?.phase == CodexPhase.EMPTY }
        assertEquals(THREAD_A, memory.lastThread(h1.hostKey))
        assertEquals(THREAD_A, model.state.value?.lastThreadId)

        // A session that does not answer is not proof that it is gone.
        open(model, SLOW)
        until { model.state.value?.state?.history?.phase == CodexPhase.ERROR }
        assertEquals("no_reply", model.state.value?.state?.history?.failure)
        assertEquals(THREAD_A, memory.lastThread(h1.hostKey))

        open(model, THREAD_B)
        until { model.state.value?.state?.history?.let { it.threadId == THREAD_B && it.phase == CodexPhase.EMPTY } == true }
        assertEquals(THREAD_B, memory.lastThread(h1.hostKey))

        links.last().deleted += THREAD_B
        onMain { model.state.value?.actions?.close?.invoke() }
        until { model.state.value?.state?.history?.threadId == null }
        open(model, THREAD_B)
        until { model.state.value?.state?.history?.failure == "thread_not_found" }
        assertNull(memory.lastThread(h1.hostKey))
        assertNull(model.state.value?.lastThreadId)
    }

    @Test
    fun theSameMacKeepsItsControllerAndAnotherMacOrDeviceStartsAfresh() = withModel { model ->
        onMain { model.bind(h1) }
        until { model.state.value?.state?.sessions?.phase == CodexPhase.READY }
        open(model, THREAD_A)
        until { model.state.value?.state?.history?.phase == CodexPhase.EMPTY }
        onMain { model.state.value?.actions?.updateDraft?.invoke("kept draft") }
        val first = checkNotNull(model.state.value)

        onMain { model.bind(h1) }
        assertEquals(first.generation, model.state.value?.generation)
        assertEquals("kept draft", model.state.value?.state?.draft)
        assertEquals(1, links.size)

        // Same Mac with a rebuilt device identity: the Mac looks follow-ups up by device, so this is another owner.
        val rebuilt = h1.copy(deviceKey = "rebuilt-device")
        onMain { model.bind(rebuilt) }
        val second = checkNotNull(model.state.value)
        assertNotEquals(first.generation, second.generation)
        assertSame(rebuilt, second.owner)
        assertNull(second.state.history.threadId)
        assertEquals(1, links[0].detached)
        assertEquals("rebuilt-device", links[1].owner.deviceKey)

        onMain { model.bind(h2) }
        until { model.state.value?.state?.sessions?.phase == CodexPhase.READY }
        assertEquals(h2, model.state.value?.owner)
        assertNull(model.state.value?.lastThreadId)
        assertEquals(THREAD_A, memory.lastThread(h1.hostKey))
        assertEquals(1, links[1].detached)

        onMain { model.bind(null) }
        assertNull(model.state.value)
        assertEquals(1, links[2].detached)
    }

    @Test
    fun aRevokedPhoneClosesCodexAndForgetsTheMacsLastSession() = runBlocking {
        val profile = PhoneProfile(offer("mac-1"), PhoneIdentity.generate(), requiresPairing = true)
        val owner = PhoneOwner.of(profile)
        memory.rememberThread(owner.hostKey, THREAD_A)
        val phone = PhoneConnectionViewModel(loadProfile = { profile }, saveProfile = {})
        val model = model()
        try {
            onMain { model.followPhone(phone) }
            until { phone.state.value.status == PhoneStatus.AuthorizationLost }
            until { memory.lastThread(owner.hostKey) == null }
            assertNull(model.state.value)
        } finally {
            withContext(main) {
                model.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                phone.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    private fun model() = CodexViewModel({ owner, _ ->
        val mac = ScriptedMac(owner)
        links += mac
        CodexBackend({ mac }, MemoryStore())
    }, memory)

    private fun withModel(test: suspend (CodexViewModel) -> Unit) = runBlocking {
        val model = model()
        try {
            test(model)
        } finally {
            withContext(main) {
                model.bind(null)
                model.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    private suspend fun open(model: CodexViewModel, threadId: String) = onMain { model.state.value?.actions?.open?.invoke(threadId) }

    private suspend fun <T> onMain(block: () -> T): T = withContext(main) { block() }

    private class MemoryStore : CodexPendingStore {
        @Volatile var pending: CodexPendingSend? = null
        override suspend fun load(): CodexPendingSend? = pending
        override suspend fun save(pending: CodexPendingSend) {
            this.pending = pending
        }

        override suspend fun clear() {
            pending = null
        }
    }

    /** A Mac that lists two sessions. [SLOW] never answers and [deleted] sessions are gone. */
    private class ScriptedMac(val owner: PhoneOwner) : CodexLink {
        val deleted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        @Volatile var detached = 0

        override suspend fun request(type: String, fields: String): String? = when (type) {
            "codex.status" -> """{"protocol":1,"enabled":true,"readOnly":true,"approvals":"declined","maxPromptBytes":4000}"""
            "codex.sessions.list" -> """{"sessions":[
                {"id":"$THREAD_A","title":"Same title","cwd":"/Users/a/one/app","updatedAt":2,"busy":false},
                {"id":"$THREAD_B","title":"Same title","cwd":"/Users/a/two/app","updatedAt":1,"busy":false}]}"""
            "codex.session.read" -> {
                val threadId = Json.parseToJsonElement(fields).jsonObject.getValue("threadId").jsonPrimitive.content
                when (threadId) {
                    SLOW -> null
                    in deleted -> """{"error":"thread_not_found"}"""
                    else -> """{"threadId":"$threadId","entries":[]}"""
                }
            }
            else -> """{"error":"unsupported_request"}"""
        }

        override fun attach(listener: CodexLinkListener): CodexLinkAttachment {
            listener.onAvailable(true)
            return CodexLinkAttachment { detached++ }
        }
    }
}

private fun offer(serverId: String): PhoneOffer = PhoneOffer.parse(buildJsonObject {
    put("v", 2)
    put("serverId", serverId)
    put("minimumSecurityMode", "protected")
    put("daemonPublicKeyB64", standardBase64(ByteArray(32).also { SecureRandom().nextBytes(it) }))
    put("relay", buildJsonObject {
        put("endpoint", "127.0.0.1:9")
        put("useTls", false)
    })
})
