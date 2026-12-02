package com.andychen.magpie_android.codex

import android.content.Intent

/** Release builds have no fixture. */
@Suppress("UNUSED_PARAMETER")
internal fun codexFixtureBackend(intent: Intent?): CodexBackend? = null
