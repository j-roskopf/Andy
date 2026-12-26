// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDError.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The enum is a sealed exception class. Coroutine
// cancellation stays a CancellationException and is never turned into Cancelled.
package dev.sebastiano.geppetto.session.connection

import dev.sebastiano.geppetto.ard.crypto.CryptoException
import dev.sebastiano.geppetto.ard.crypto.DiffieHellmanLogin
import dev.sebastiano.geppetto.ard.crypto.RecordException
import dev.sebastiano.geppetto.ard.crypto.SRPLogin
import dev.sebastiano.geppetto.ard.protocol.CompressionException
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.session.transport.TransportException
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

sealed class ARDException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Transport(val error: TransportException) : ARDException(error.explanation, error) {
        override fun equals(other: Any?): Boolean =
            other is Transport && other.error.javaClass == error.javaClass && other.error.message == error.message

        override fun hashCode(): Int = error.javaClass.hashCode() * 31 + (error.message?.hashCode() ?: 0)

        override fun toString(): String = "Transport(${error.javaClass.simpleName}: ${error.message})"
    }

    data object ClosedByPeer : ARDException("the connection was closed by the server")

    /** The Mac refused the connection before any login, with its reason. */
    data class Refused(val reason: String) : ARDException(reason)

    /**
     * The login was rejected. A Mac gives no reason, and answers the same way for a wrong password
     * and for an account without screen sharing permission.
     */
    data object AuthenticationFailed : ARDException("the login was rejected")

    /** The name or password is longer than the login type can carry. */
    data object CredentialTooLong : ARDException("the name or password is too long")

    /**
     * The login went through but whatever answered could not prove it is the Mac: it does not
     * hold the account's SRP verifier. Possibly a machine in the middle.
     */
    data object ServerNotAuthenticated : ARDException(SERVER_NOT_AUTHENTICATED_EXPLANATION)

    /**
     * The session would not be encrypted where it must be: a Mac that says it will not encrypt
     * (a Mac always does), or any server when [ARDConnection.Configuration.requiresEncryption]
     * is set. Nothing beyond the login was sent.
     */
    data class NotEncrypted(val detail: String) : ARDException(detail)

    /** The server is not something this client can talk to. */
    data class Unsupported(val detail: String) : ARDException(detail)

    /** The server is not speaking Apple's protocol at all (another RFB version): nothing was sent. */
    data class OtherProtocol(val detail: String) : ARDException(detail)

    /** The Mac sent something that breaks the protocol. */
    data class ProtocolViolation(val detail: String) : ARDException(detail)

    /**
     * Kept for parity with upstream. Here a cancelled coroutine ends with its
     * [CancellationException] instead.
     */
    data object Cancelled : ARDException("cancelled")

    companion object {
        const val SERVER_NOT_AUTHENTICATED_EXPLANATION =
            "The computer accepted the password but could not prove it is the Mac it claims to be. " +
                "It may not be the computer you meant to reach."

        /**
         * The failure as an [ARDException]. A [CancellationException] is not converted: callers
         * rethrow it before calling this.
         */
        fun from(error: Throwable): ARDException = when (error) {
            is ARDException -> error
            is TransportException.Closed -> ClosedByPeer
            is TransportException -> Transport(error)
            is WireException.Truncated -> ClosedByPeer
            is WireException.Malformed -> ProtocolViolation(error.reason)
            is RecordException -> ProtocolViolation("record layer: ${error.message}")
            is CryptoException -> ProtocolViolation("cryptography: ${error.message}")
            is SRPLogin.LoginException.Crypto -> ProtocolViolation("cryptography: ${error.message}")
            is DiffieHellmanLogin.LoginException.Crypto -> ProtocolViolation("cryptography: ${error.message}")
            is CompressionException -> ProtocolViolation("compression: ${error.message}")
            is IOException -> Transport(TransportException.Other(error.message ?: error.javaClass.simpleName))
            else -> Transport(TransportException.Other(error.toString()))
        }
    }
}
