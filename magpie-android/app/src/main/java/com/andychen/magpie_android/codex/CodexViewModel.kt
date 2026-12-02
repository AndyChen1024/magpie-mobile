package com.andychen.magpie_android.codex

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.andychen.magpie.shared.codex.CodexController
import com.andychen.magpie.shared.codex.CodexLink
import com.andychen.magpie.shared.codex.CodexPendingStore
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where Codex requests go and where the open follow-up is kept. */
internal class CodexBackend(val link: (CoroutineScope) -> CodexLink, val store: CodexPendingStore)

internal class CodexViewModel(backend: CodexBackend) : ViewModel() {
    private val controller = CodexController(
        backend.link(viewModelScope), backend.store, { System.currentTimeMillis() }, { UUID.randomUUID().toString() }
    )
    private val mutable = MutableStateFlow(controller.state)
    val state = mutable.asStateFlow()
    private val observation = controller.observe { mutable.value = it }

    val actions = controller.actions()

    init {
        controller.start()
    }

    override fun onCleared() {
        observation.cancel()
        controller.close()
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
)
