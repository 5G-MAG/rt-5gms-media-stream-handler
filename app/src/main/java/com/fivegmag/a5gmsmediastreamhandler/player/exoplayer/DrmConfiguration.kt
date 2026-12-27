package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import java.util.UUID

/**
 * The DRM configuration that the 5GMSd-Aware Application gives the Media Player for protected content (TS 26.501 clause 5.14.2: the Media Access
 * Client requests licenses from the license server via reference point M13d and hands the encrypted samples to the DRM Client).
 *
 * @param schemeUuid the DRM system, by its unique system identifier (for example the Widevine or the PlayReady UUID of the platform)
 * @param licenseUri the license server; null: the one that the ContentProtection element of the manifest names applies
 * @param licenseRequestHeaders HTTP headers of the license request that are not authorization tokens
 * @param multiSession true when the content has several keys, so that a license is requested for each key identifier with a DRM session of its own
 */
data class DrmConfiguration(
    val schemeUuid: UUID,
    val licenseUri: String? = null,
    val licenseRequestHeaders: Map<String, String> = emptyMap(),
    val multiSession: Boolean = false
)
