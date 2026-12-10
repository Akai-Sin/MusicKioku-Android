package io.github.akaisin.musickioku

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

object SpotifyPkce {
    const val REDIRECT = "io.github.akaisin.musickioku.spotify://callback"
    private val clientPattern = Regex("[0-9a-fA-F]{32}")
    fun validClientId(value: String): Boolean = clientPattern.matches(value)
    private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun random(): String = encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
    fun challenge(verifier: String): String = encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    fun stateMatches(expected: String, actual: String?): Boolean =
        actual != null && expected.isNotEmpty() && MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))
}
