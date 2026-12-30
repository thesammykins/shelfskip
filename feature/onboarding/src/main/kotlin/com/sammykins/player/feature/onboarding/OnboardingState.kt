package com.sammykins.player.feature.onboarding

import androidx.compose.runtime.Immutable
import com.sammykins.player.plex.HomeUser

@Immutable
data class ServerOption(
    val identifier: String,
    val name: String,
)

/** Every step between a fresh install and a connected server. */
@Immutable
sealed interface OnboardingState {
    /** Asking Plex for a link code or for the account's servers. */
    data object Starting : OnboardingState

    data class Users(
        val users: List<HomeUser>,
        val offline: Boolean,
    ) : OnboardingState

    data class Pin(
        val user: HomeUser,
        val digits: Int = 0,
        val wrong: Boolean = false,
    ) : OnboardingState {
        val checking get() = digits == 4
    }

    data object NoAccess : OnboardingState

    /** Waiting for the person to approve [code] at [link], typed or scanned from the QR code. */
    data class Linking(
        val code: String,
        val link: String,
    ) : OnboardingState

    data class ChoosingServer(
        val servers: List<ServerOption>,
    ) : OnboardingState

    data class Connecting(
        val server: String,
    ) : OnboardingState

    data object NoServers : OnboardingState

    data class SignInRequired(
        val canOpenDownloads: Boolean,
    ) : OnboardingState

    /**
     * Plex or the server did not answer. [server] names the saved server, if there is one. [serversOff] means the
     * viewer turned off others that could stand in.
     */
    data class Unreachable(
        val server: String?,
        val serversOff: Boolean = false,
    ) : OnboardingState
}
