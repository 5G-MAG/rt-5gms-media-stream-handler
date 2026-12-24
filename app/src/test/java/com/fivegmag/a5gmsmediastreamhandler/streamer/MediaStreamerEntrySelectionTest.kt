package com.fivegmag.a5gmsmediastreamhandler.streamer

import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * ProjectTrackers issue 20 (content publishing, Media Stream Handler), cases 50c6a7b846e5 and 953abbfb8fd9: the Media Streamer selects a Media Streamer Entry
 * by the contentType or protocol and by the conformance profiles that the entry declares (TS 26.510 V19.2.0 table 8.9.3.1-1: "Used by the Media Client to
 * select a contribution configuration").
 */
class MediaStreamerEntrySelectionTest {
    private val ingest = "http://dashif.org/ingest/v1.2/interface-1"
    private val dash = "application/dash+xml"

    private fun withProtocol(locator: String, profiles: List<String>? = null) = EntryPoint(locator, null, profiles?.let { ArrayList(it) }, ingest)
    private fun withType(locator: String, type: String, profiles: List<String>? = null) = EntryPoint(locator, type, profiles?.let { ArrayList(it) })

    // table 8.9.3.1-1 (contentType): "This property shall be mutually exclusive with protocol."
    @Test
    fun case_50c6a7b846e5_anEntryThatHasBothAContentTypeAndAProtocolIsNotSelected() {
        val both = EntryPoint("https://as.example/both", dash, null, ingest)
        val capabilities = StreamerCapabilities(protocols = setOf(ingest), contentTypes = setOf(dash))
        assertNull(MediaStreamerEntries.select(listOf(both), capabilities))
    }

    @Test
    fun case_50c6a7b846e5_anEntryThatHasNeitherIsNotSelected() {
        val capabilities = StreamerCapabilities(protocols = setOf(ingest), contentTypes = setOf(dash))
        assertNull(MediaStreamerEntries.select(listOf(EntryPoint("https://as.example/none", null, null)), capabilities))
    }

    @Test
    fun case_50c6a7b846e5_anEntryIsSelectedByItsContentTypeWhenTheStreamerHandlesThatType() {
        val capabilities = StreamerCapabilities(contentTypes = setOf(dash))
        val chosen = MediaStreamerEntries.select(listOf(withProtocol("https://as.example/a"), withType("https://as.example/b", "application/dash+xml; charset=utf-8")), capabilities)
        assertEquals("https://as.example/b", chosen!!.locator)
    }

    @Test
    fun case_50c6a7b846e5_anEntryIsSelectedByItsProtocolWhenTheStreamerHandlesThatProtocol() {
        val capabilities = StreamerCapabilities(protocols = setOf(ingest))
        val chosen = MediaStreamerEntries.select(listOf(withType("https://as.example/b", dash), withProtocol("https://as.example/a")), capabilities)
        assertEquals("https://as.example/a", chosen!!.locator)
    }

    @Test
    fun case_50c6a7b846e5_theFirstEntryThatTheStreamerCanUseIsSelectedInTheGivenOrder() {
        val capabilities = StreamerCapabilities(protocols = setOf(ingest))
        val chosen = MediaStreamerEntries.select(listOf(withProtocol("https://as.example/1"), withProtocol("https://as.example/2")), capabilities)
        assertEquals("https://as.example/1", chosen!!.locator)
    }

    @Test
    fun case_50c6a7b846e5_withNothingThatTheStreamerHandlesNoEntryIsSelected() {
        assertNull(MediaStreamerEntries.select(listOf(withProtocol("https://as.example/1")), StreamerCapabilities()))
        assertNull(MediaStreamerEntries.select(emptyList(), StreamerCapabilities(protocols = setOf(ingest))))
    }

    // table 8.9.3.1-1 (profiles): "Used by the Media Client to select a contribution configuration."
    @Test
    fun case_953abbfb8fd9_anEntryWhoseProfilesTheStreamerDoesNotSupportIsLeftOut() {
        val capabilities = StreamerCapabilities(protocols = setOf(ingest), profiles = setOf("urn:example:p2"))
        val chosen = MediaStreamerEntries.select(listOf(withProtocol("https://as.example/1", listOf("urn:example:p1")), withProtocol("https://as.example/2", listOf("urn:example:p1", "urn:example:p2"))), capabilities)
        assertEquals("https://as.example/2", chosen!!.locator)
    }

    @Test
    fun case_953abbfb8fd9_anEntryWithoutProfilesIsUsableAndAnEmptySetOfSupportedProfilesSupportsAll() {
        val withoutProfiles = withProtocol("https://as.example/1")
        assertEquals(withoutProfiles, MediaStreamerEntries.select(listOf(withoutProfiles), StreamerCapabilities(protocols = setOf(ingest), profiles = setOf("urn:example:p2"))))
        val declared = withProtocol("https://as.example/2", listOf("urn:example:p1"))
        assertEquals(declared, MediaStreamerEntries.select(listOf(declared), StreamerCapabilities(protocols = setOf(ingest))))
    }

    @Test
    fun case_953abbfb8fd9_anEmptyListOfProfilesIsTakenAsNoProfiles() {
        val empty = withProtocol("https://as.example/1", emptyList())
        assertEquals(empty, MediaStreamerEntries.select(listOf(empty), StreamerCapabilities(protocols = setOf(ingest), profiles = setOf("urn:example:p2"))))
    }
}
