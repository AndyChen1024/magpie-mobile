package com.andychen.magpie_android.phone

import java.security.MessageDigest

/**
 * Who this phone is paired as: the trusted Mac (H) and this phone's signing
 * identity. Both are one-way digests, so they can name files and preferences
 * without exposing the Mac key or the device key.
 */
internal data class PhoneOwner(val hostKey: String, val deviceKey: String) {
    /** One namespace per Mac and device identity, for records the Mac looks up by device. */
    val storageKey: String get() = sha256Hex("$hostKey\n$deviceKey")

    companion object {
        fun of(profile: PhoneProfile) = PhoneOwner(profile.offer.hostKey, profile.identity.deviceId)
    }
}

/** An authorized connection together with the pairing it was authorized for. */
internal class PhoneBinding(val session: PhoneRelaySession, val owner: PhoneOwner)

/** A pairing the person started that finished with a verified Mac. Shown once. */
internal data class PairingCompletion(val id: Long, val owner: PhoneOwner, val hostName: String)

internal fun sha256Hex(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }
