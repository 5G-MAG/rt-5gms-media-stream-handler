package com.fivegmag.a5gmsmediastreamhandler.streamer

import com.fivegmag.a5gmscommonlibrary.models.EntryPoint

/**
 * What the Media Streamer can do at reference point M4u, by which it chooses a Media Streamer Entry: the contribution protocols (term identifiers, for an
 * entry that has a protocol), the content types of the documents that it can use (for an entry that has a contentType) and the conformance profiles that it
 * supports. Empty profiles support all of them, as the supportedProfiles of the Media Session Handler do. Nothing is handled unless it is listed; see [DEFAULT].
 */
data class StreamerCapabilities(
    val protocols: Set<String> = emptySet(),
    val contentTypes: Set<String> = emptySet(),
    val profiles: Set<String> = emptySet()
) {
    companion object {
        /**
         * What the Media Streamer handles as it is: the one contribution protocol that TS 26.512 V19.3.0 lists for reference point M4u (table
         * 10.4.1-1, the term identifier of the DASH-IF push-based content ingest protocol), any profile.
         */
        val DEFAULT = StreamerCapabilities(protocols = setOf(ContributionProtocols.DASH_IF_INGEST_INTERFACE_1))
    }
}

/** The term identifiers of the contribution protocols at reference point M4u (TS 26.512 V19.3.0 table 10.4.1-1) */
object ContributionProtocols {
    const val DASH_IF_INGEST_INTERFACE_1 = "http://dashif.org/ingest/v1.2/interface-1"
}

/**
 * The choice of the Media Streamer Entry (TS 26.512 V19.3.0 clause 4.7.2.1: "Based on the MIME media type or protocol, as well as the conformance profiles
 * declared in the Service Access Information, one of these Media Entry Points is selected"; TS 26.510 V19.2.0 table 8.9.3.1-1: the contentType and the
 * profiles of a Media Entry Point of a contribution configuration are "Used by the Media Client to select a contribution configuration").
 */
object MediaStreamerEntries {
    /**
     * The first entry, in the order given, that the Media Streamer can use; null if there is none. An entry is usable if
     * - it has exactly one of contentType and protocol (table 8.9.3.1-1: the two are mutually exclusive, and one of them is 1..1), and that one is handled;
     * - it declares no profile, or declares one that is supported (an empty list of profiles is no profile: 0..1 and "shall contain at least one item").
     * An entry that breaks the exclusion is not read for either of the two: implementation choice, text silent on what a client does with such an entry.
     * A media type is compared without parameters and case-insensitively (RFC 2045 clause 5.1).
     */
    fun select(entryPoints: List<EntryPoint>, capabilities: StreamerCapabilities): EntryPoint? =
        entryPoints.firstOrNull { usable(it, capabilities) }

    private fun usable(entry: EntryPoint, capabilities: StreamerCapabilities): Boolean {
        val hasType = !entry.contentType.isNullOrEmpty()
        val hasProtocol = !entry.protocol.isNullOrEmpty()
        if (hasType == hasProtocol) return false
        val handled = if (hasProtocol) entry.protocol in capabilities.protocols else mediaType(entry.contentType!!) in capabilities.contentTypes.map { mediaType(it) }
        if (!handled) return false
        val declared = entry.profiles.orEmpty()
        return capabilities.profiles.isEmpty() || declared.isEmpty() || declared.any { it in capabilities.profiles }
    }

    private fun mediaType(value: String) = value.substringBefore(';').trim().lowercase()
}
