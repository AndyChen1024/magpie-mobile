package com.andychen.magpie_android.codex

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.andychen.magpie.shared.codex.CodexController
import com.andychen.magpie.shared.codex.CodexLink
import com.andychen.magpie.shared.codex.CodexPendingStore
import com.andychen.magpie.shared.codex.CodexPhase
import com.andychen.magpie.shared.codex.CodexState
import com.andychen.magpie_android.phone.PhoneConnectionViewModel
import com.andychen.magpie_android.phone.PhoneOwner
import com.andychen.magpie_android.phone.PhoneStatus
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Where Codex requests go and where the open follow-up is kept. */
internal class CodexBackend(val link: (CoroutineScope) -> CodexLink, val store: CodexPendingStore)

/** Remembers the last session the person opened on each Mac. */
internal interface CodexThreadMemory {
    fun lastThread(hostKey: String): String?
    fun rememberThread(hostKey: String, threadId: String)
    fun forgetThread(hostKey: String)
}

/** The Codex controller of the current Mac and device identity. */
internal class CodexHostState(
    val owner: PhoneOwner,
    val generation: Long,
    val state: CodexState,
    val actions: CodexActions,
    /** The last session opened and read on this Mac, if any. */
    val lastThreadId: String?,
)

/**
 * Owns one Codex controller per paired Mac and device identity. Reconnecting
 * to the same Mac keeps the controller and its drafts. Another Mac, another
 * device identity, an unpaired phone or a revoked one closes it, so nothing
 * from the previous owner is published or written to the new connection.
 */
internal class CodexViewModel(
    private val open: (PhoneOwner, CoroutineScope) -> CodexBackend,
    private val memory: CodexThreadMemory,
) : ViewModel() {
    private class Host(
        val owner: PhoneOwner,
        val scope: CoroutineScope,
        val controller: CodexController,
        val actions: CodexActions,
    )

    private var host: Host? = null
    private var generation = 0L
    private val mutable = MutableStateFlow<CodexHostState?>(null)
    val state: StateFlow<CodexHostState?> = mutable.asStateFlow()
    private var following = false

    /** Follows the saved pairing: a controller while it is authorized, none while unpaired or revoked. */
    fun followPhone(phone: PhoneConnectionViewModel) {
        if (following) return
        following = true
        viewModelScope.launch {
            combine(phone.owner, phone.state.map { it.status }) { owner, status -> owner to status }
                .distinctUntilChanged()
                .collect { (owner, status) ->
                    if (status == PhoneStatus.AuthorizationLost && owner != null) memory.forgetThread(owner.hostKey)
                    val authorized = status != PhoneStatus.Unpaired && status != PhoneStatus.AuthorizationLost
                    bind(owner?.takeIf { authorized })
                }
        }
    }

    /** Starts Codex for [owner], keeps the current controller if it already belongs to it, or stops it. */
    fun bind(owner: PhoneOwner?) {
        if (host?.owner == owner) return
        stop()
        if (owner == null) return
        val current = ++generation
        val scope = CoroutineScope(SupervisorJob(viewModelScope.coroutineContext[Job]) + viewModelScope.coroutineContext.minusKey(Job))
        val backend = open(owner, scope)
        val controller = CodexController(
            backend.link(scope), backend.store, { System.currentTimeMillis() }, { UUID.randomUUID().toString() }
        )
        val actions = controller.actions()
        val next = Host(owner, scope, controller, actions)
        host = next
        publish(next, current, controller.state)
        val observation = controller.observe { codex ->
            if (generation == current) publish(next, current, codex)
        }
        scope.coroutineContext[Job]?.invokeOnCompletion { observation.cancel() }
        controller.start()
    }

    private fun publish(host: Host, current: Long, codex: CodexState) {
        val hostKey = host.owner.hostKey
        val history = codex.history
        val threadId = history.threadId
        if (threadId != null) {
            // Only a session read back on this connection is remembered. Only an explicit miss forgets it.
            if (history.phase == CodexPhase.READY || history.phase == CodexPhase.EMPTY) {
                if (memory.lastThread(hostKey) != threadId) memory.rememberThread(hostKey, threadId)
            } else if (history.phase == CodexPhase.ERROR && history.failure == "thread_not_found" &&
                memory.lastThread(hostKey) == threadId
            ) {
                memory.forgetThread(hostKey)
            }
        }
        mutable.value = CodexHostState(host.owner, current, codex, host.actions, memory.lastThread(hostKey))
    }

    private fun stop() {
        val previous = host ?: return
        host = null
        generation++
        mutable.value = null
        previous.controller.close()
        previous.scope.cancel()
    }

    override fun onCleared() = stop()

    companion object {
        /** The real backend: the bound connection of this owner and its own follow-up record. */
        fun phoneBackend(phone: PhoneConnectionViewModel, directory: java.io.File): (PhoneOwner, CoroutineScope) -> CodexBackend =
            { owner, scope ->
                val sessions = phone.binding
                    .map { binding -> binding?.takeIf { it.owner == owner }?.session }
                    .stateIn(scope, SharingStarted.Eagerly, phone.binding.value?.takeIf { it.owner == owner }?.session)
                CodexBackend({ linkScope -> PhoneCodexLink(sessions, linkScope, phone::confirmAuthorization) },
                    CodexPendingFileStore(directory, owner.storageKey))
            }
    }
}

internal fun CodexController.actions() = CodexActions(
    refresh = ::refresh,
    loadMoreSessions = ::loadMoreSessions,
    open = ::openSession,
    close = ::closeSession,
    loadEarlier = ::loadEarlier,
    updateDraft = ::updateDraft,
    send = ::send,
    resend = ::resend,
    check = ::checkDelivery,
    discard = ::discardSend,
    editAgain = ::editAgain,
    discardUnreadable = ::discardUnreadableRecord,
)

internal class CodexActions(
    val refresh: () -> Unit,
    val loadMoreSessions: () -> Unit,
    val open: (String) -> Unit,
    val close: () -> Unit,
    val loadEarlier: () -> Unit,
    val updateDraft: (String) -> Unit,
    val send: () -> Unit,
    val resend: () -> Unit,
    val check: () -> Unit,
    val discard: () -> Unit,
    val editAgain: () -> Unit,
    val discardUnreadable: () -> Unit = {},
)

/** In-memory memory for scripted data and tests. */
internal class InMemoryThreadMemory : CodexThreadMemory {
    private val threads = HashMap<String, String>()
    override fun lastThread(hostKey: String): String? = threads[hostKey]
    override fun rememberThread(hostKey: String, threadId: String) {
        threads[hostKey] = threadId
    }

    override fun forgetThread(hostKey: String) {
        threads.remove(hostKey)
    }
}
