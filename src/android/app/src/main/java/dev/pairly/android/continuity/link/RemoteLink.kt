package dev.pairly.android.continuity.link

import dev.pairly.android.network.PairingLink
import java.net.InetAddress

/**
 * The `pairly://remote?...` link the PC shows as a QR code while unlocking is being set up. The certificate fingerprint comes
 * from the PC's own screen, so the phone talks to that PC and no other.
 */
data class RemoteLink(val pcName: String, val addresses: List<String>, val port: Int, val fingerprint: String, val secret: String) {
    companion object {
        private val fingerprintPattern = Regex("^[0-9a-f]{64}$")
        private val secretPattern = Regex("^[0-9a-f]{32}$")

        fun parse(text: String?): RemoteLink? {
            val parameters = PairingLink.parameters(text, "remote") ?: return null
            val addresses = PairingLink.addresses(parameters["ip"]) ?: return null
            // All are plain numbers here, so nothing is looked up.
            if (addresses.any { !UpSnapClient.isHome(InetAddress.getByName(it)) }) return null
            return RemoteLink(
                parameters["name"].orEmpty().filterNot(Char::isISOControl).trim().take(64).ifBlank { "Windows PC" }, addresses,
                parameters["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null,
                parameters["fp"]?.takeIf(fingerprintPattern::matches) ?: return null,
                parameters["code"]?.takeIf(secretPattern::matches) ?: return null
            )
        }
    }
}
