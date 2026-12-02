package com.andychen.magpie.shared.codex

/**
 * The paired Mac's authorized connection. The platform reuses the phone
 * pairing identity and protected channel, and never opens a second one.
 */
interface CodexLink {
    /**
     * Writes one request and waits for its reply. Returns the reply body, or
     * null when no reply arrived. Null says nothing about whether the Mac got
     * the request.
     */
    suspend fun request(type: String, fields: String): String?

    /** Reports the current availability at once, then every change and host event in arrival order. */
    fun attach(listener: CodexLinkListener): CodexLinkAttachment
}

interface CodexLinkListener {
    fun onAvailable(available: Boolean)
    fun onEvent(event: String)
}

fun interface CodexLinkAttachment {
    fun detach()
}

/** Native storage for the one follow-up whose outcome is still open. */
interface CodexPendingStore {
    suspend fun load(): CodexPendingSend?
    suspend fun save(pending: CodexPendingSend)
    suspend fun clear()
}

fun interface CodexClock {
    fun nowMs(): Long
}

/** Returns a new random id matching `[A-Za-z0-9_-]{16,64}`, such as a UUID. */
fun interface CodexOperationIds {
    fun next(): String
}

fun interface CodexObserver {
    fun onState(state: CodexState)
}
