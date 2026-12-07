package com.andychen.magpie_android.phone

import androidx.lifecycle.viewModelScope
import com.andychen.magpie.shared.usage.UsageFailure
import com.andychen.magpie.shared.usage.UsagePeriod
import com.andychen.magpie_android.usage.PairedUsageSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneConnectionViewModelTest {
    @Test
    fun reconnectNowRestartsTheSavedIdentityEvenDuringAnAutomaticAttempt() = withDisconnectedPhone {
        val retryReading = CompletableDeferred<Unit>()
        oldMac.onRequest = { _, request ->
            if (request.string("type") == "host.get") retryReading.complete(Unit)
        }
        withTimeout(5_000) { retryReading.await() }
        assertTrue(model.state.value.working)
        assertTrue(model.state.value.canScan)
        assertTrue(model.state.value.canRetry)
        respondWithOldName()
        reconnectOld()
        assertEquals(3, oldMac.count("device.auth"))
    }

    @Test
    fun deviceRevocationInAUsageReplyRequiresPairingAgain() = withDisconnectedPhone {
        respondWithOldName()
        reconnectOld()
        val session = checkNotNull(model.session.value)
        oldMac.onRequest = { connection, request ->
            if (request.string("type") == "usage.summary") {
                connection.reply(request, buildJsonObject { put("error", "device_not_authorized") })
            }
        }
        val source = PairedUsageSource(
            { type, fields -> session.exchange(type, fields, timeoutMs = 5_000) },
            { model.session.value === session && session.isOpen },
            session::authorizationLost
        )
        assertEquals(UsageFailure.DEVICE_NOT_AUTHORIZED, source.summary(UsagePeriod.TODAY).failure)
        until { model.state.value.status == PhoneStatus.AuthorizationLost }
        assertNull(model.session.value)
        assertTrue(store.saved.requiresPairing)
        assertEquals(oldProfile.identity.publicKey, store.saved.identity.publicKey)
        assertFalse(model.state.value.canRetry)
    }

    @Test
    fun cancelledScanKeepsTheSavedPairingAndResumesAutomaticRetry() = withDisconnectedPhone {
        assertTrue(model.beginScan())
        assertFalse(model.beginScan())
        model.finishScan(null)
        assertFallback(PhoneProblem.RelayUnavailable)
        respondWithOldName()
        until { model.state.value.status == PhoneStatus.Connected }
        assertOldConnection()
    }

    @Test
    fun invalidCodeLeavesBothRecoveryActionsAvailable() = withDisconnectedPhone {
        // A result without a scan reservation cannot start pairing.
        model.finishScan("invalid")
        assertEquals(PhoneProblem.RelayUnavailable, model.state.value.problem)
        assertTrue(model.beginScan())
        model.finishScan("https://example.invalid/")
        assertFallback(PhoneProblem.InvalidCode)
        respondWithOldName()
        reconnectOld()
    }

    @Test
    fun cameraDenialReleasesTheScanAndKeepsTheSavedIdentity() = withDisconnectedPhone {
        assertTrue(model.beginScan())
        model.finishScan(null, cameraDenied = true)
        assertFallback(PhoneProblem.CameraDenied)
        respondWithOldName()
        reconnectOld()
    }

    @Test
    fun expiredReplacementOnTheSameMacDoesNotOverwriteTheSavedOffer() = withDisconnectedPhone {
        oldMac.onRequest = { connection, request ->
            if (request.string("type") == "device.pair") {
                connection.reply(request, buildJsonObject { put("error", "invalid_pairing") })
            }
        }
        assertTrue(model.beginScan())
        model.finishScan(pairingLink(oldMac.offer))
        assertFallback(PhoneProblem.ExpiredCode)
        assertEquals(0, store.saveAttempts)
        assertEquals(oldProfile.identity.publicKey, oldMac.lastPublicKey("device.pair"))
        respondWithOldName()
        reconnectOld()
    }

    @Test
    fun lostReplacementAcknowledgementLeavesTheOldProfileRetryable() = withDisconnectedPhone {
        FakeMac().use { candidateMac ->
            candidateMac.onRequest = { connection, _ -> connection.close() }
            assertTrue(model.beginScan())
            model.finishScan(pairingLink(candidateMac.offer))
            assertFallback(PhoneProblem.RelayUnavailable)
            assertEquals(1, candidateMac.count("device.pair"))
            assertEquals(0, candidateMac.count("device.auth"))
            respondWithOldName()
            reconnectOld()
        }
    }

    @Test
    fun storageFailureAfterNewAuthorizationKeepsTheSavedProfile() = withDisconnectedPhone {
        FakeMac().use { candidateMac ->
            candidateMac.onRequest = { connection, request -> connection.acceptPairing(request) }
            store.beforeSave = { throw IOException("simulated disk failure") }
            assertTrue(model.beginScan())
            model.finishScan(pairingLink(candidateMac.offer))
            assertFallback(PhoneProblem.Storage)
            assertEquals(1, store.saveAttempts)
            assertEquals(0, candidateMac.count("host.get"))
            respondWithOldName()
            reconnectOld()
        }
    }

    @Test
    fun acceptedScanWinsAgainstAnOldRetryAndPublishesTheNewMacOnlyAfterSaving() = withDisconnectedPhone {
        val oldRead = CompletableDeferred<Pair<FakeMac.Connection, JsonObject>>()
        oldMac.onRequest = { connection, request -> oldRead.complete(connection to request) }
        val (oldConnection, oldRequest) = withTimeout(5_000) { oldRead.await() }
        assertTrue(model.state.value.working)
        assertTrue(model.beginScan())
        // This reply was already in flight when the user opened the camera.
        oldConnection.replyHost(oldRequest, "Old Mac")
        assertTrue(model.state.value.scanning)
        assertNull(model.session.value)

        FakeMac().use { candidateMac ->
            val pair = CompletableDeferred<Pair<FakeMac.Connection, JsonObject>>()
            candidateMac.onRequest = { connection, request ->
                when (request.string("type")) {
                    "device.pair" -> pair.complete(connection to request)
                    "host.get" -> connection.replyHost(request, "New Mac")
                }
            }
            val saveStarted = CompletableDeferred<PhoneProfile>()
            val allowSave = CompletableDeferred<Unit>()
            store.beforeSave = { profile ->
                saveStarted.complete(profile)
                allowSave.await()
            }
            model.finishScan(pairingLink(candidateMac.offer))
            val (candidateConnection, pairRequest) = withTimeout(5_000) { pair.await() }
            assertSame(oldProfile, store.saved)
            assertEquals(0, store.saveAttempts)
            assertNotEquals(oldProfile.identity.publicKey, pairRequest.string("publicKey"))

            candidateConnection.acceptPairing(pairRequest)
            val candidate = withTimeout(5_000) { saveStarted.await() }
            assertSame(oldProfile, store.saved)
            assertNull(model.session.value)
            assertEquals(0, candidateMac.count("host.get"))
            allowSave.complete(Unit)

            until { model.state.value.status == PhoneStatus.Connected }
            assertEquals("New Mac", model.state.value.macName)
            assertSame(candidate, store.saved)
            assertEquals(1, store.saveAttempts)
            assertEquals(pairRequest.string("publicKey"), store.saved.identity.publicKey)
            assertEquals(candidateMac.offer.relayUrl, store.saved.offer.relayUrl)

            // Saved, authorized and verified: the choice is offered once, for the new Mac only.
            val done = checkNotNull(model.completion.value)
            assertEquals("New Mac", done.hostName)
            assertEquals(PhoneOwner.of(candidate), done.owner)
            assertNotEquals(PhoneOwner.of(oldProfile).hostKey, done.owner.hostKey)
            assertEquals(done.owner, model.binding.value?.owner)
            model.consumeCompletion(done.id)
            assertNull(model.completion.value)
            model.readOrRetry()
            until { candidateMac.count("host.get") == 2 && !model.state.value.working }
            assertNull(model.completion.value)
        }
    }

    private class ProfileStore(var saved: PhoneProfile) {
        var beforeSave: suspend (PhoneProfile) -> Unit = {}
        var saveAttempts = 0
            private set

        suspend fun save(profile: PhoneProfile) {
            saveAttempts++
            beforeSave(profile)
            saved = profile
        }
    }

    private class DisconnectedPhone(val oldMac: FakeMac) {
        val oldProfile = PhoneProfile(oldMac.offer, PhoneIdentity.generate())
        val store = ProfileStore(oldProfile)
        val model = PhoneConnectionViewModel(loadProfile = { store.saved }, saveProfile = store::save)

        suspend fun assertFallback(problem: PhoneProblem) {
            until { model.state.value.status == PhoneStatus.Disconnected && !model.state.value.working }
            val state = model.state.value
            assertEquals(problem, state.problem)
            assertTrue(state.canScan)
            assertTrue(state.canRetry)
            assertSame(oldProfile, store.saved)
        }

        fun respondWithOldName() {
            oldMac.onRequest = { connection, request -> connection.replyHost(request, "Old Mac") }
        }

        suspend fun reconnectOld() {
            model.readOrRetry()
            until { model.state.value.status == PhoneStatus.Connected }
            assertOldConnection()
        }

        fun assertOldConnection() {
            assertEquals("Old Mac", model.state.value.macName)
            // Reconnecting, a cancelled scan or a failed new code never offers the pairing choice.
            assertNull(model.completion.value)
            assertEquals(PhoneOwner.of(oldProfile), model.owner.value)
            assertEquals(PhoneOwner.of(oldProfile), model.binding.value?.owner)
            assertEquals(oldProfile.identity.publicKey, oldMac.lastPublicKey("device.auth"))
            assertSame(oldProfile, store.saved)
        }
    }

    private fun withDisconnectedPhone(test: suspend DisconnectedPhone.() -> Unit) {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            Dispatchers.setMain(main)
            try {
                runBlocking(main) {
                    FakeMac().use { oldMac ->
                        oldMac.onRequest = { connection, _ -> connection.close() }
                        val phone = DisconnectedPhone(oldMac)
                        try {
                            phone.assertFallback(PhoneProblem.RelayUnavailable)
                            phone.test()
                        } finally {
                            phone.model.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                        }
                    }
                }
            } finally {
                Dispatchers.resetMain()
            }
        }
    }
}

private fun pairingLink(offer: PhoneOffer): String {
    val encodedOffer = base64Url(offer.json.toString().encodeToByteArray())
    val ticket = base64Url(ByteArray(32) { 0x57 })
    return "magpie-mobile://pair#offer=$encodedOffer&ticket=$ticket"
}

private fun FakeMac.lastPublicKey(type: String): String =
    received.last { it.string("type") == type }.string("publicKey")

private fun FakeMac.Connection.acceptPairing(request: JsonObject) {
    val key = decodeBase64Url(request.string("publicKey"), 32)
    val deviceId = base64Url(MessageDigest.getInstance("SHA-256").digest(key))
    reply(request, buildJsonObject { put("deviceId", deviceId) })
}

private fun FakeMac.Connection.replyHost(request: JsonObject, name: String) {
    reply(request, buildJsonObject {
        put("hostId", FakeMac.SERVER_ID)
        put("displayName", name)
        put("receipt", UUID.randomUUID().toString())
    })
}
