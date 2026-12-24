package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents as Events
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** CMCD_DATA_GENERATED (TS 26.512 V19.3.0 table 13.2.5-1): "Triggered when CMCD data was generated for a HTTP request" */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class CmcdDataGeneratedTest {
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val adapter = ExoPlayerAdapter()
    private val notifications = ArrayList<MediaPlayerNotification>()

    init {
        adapter.javaClass.getDeclaredField("notifier").also { it.isAccessible = true }.set(adapter, MediaPlayerNotifier(player, { "sid-1" }) { notifications.add(it) })
    }

    private fun resolve(uri: String, headers: Map<String, String> = emptyMap()): DataSpec =
        adapter.resolveMediaRequest(DataSpec.Builder().setUri(Uri.parse(uri)).setHttpRequestHeaders(headers).build())

    @Test
    fun case_fbf33b7a4eb4_aRequestThatCarriesCmcdDataIsNotified() {
        resolve("http://example.com/seg1.m4s", mapOf("CMCD-Request" to "bl=1200", "CMCD-Session" to "sid=\"sid-1\""))
        resolve("http://example.com/seg2.m4s?CMCD=bl%3D1200%2Csid%3D%22sid-1%22")
        assertEquals(listOf(Events.CMCD_DATA_GENERATED, Events.CMCD_DATA_GENERATED), notifications.map { it.event })
        assertTrue(notifications.all { it.mediaDeliverySessionId == "sid-1" })
    }

    @Test
    fun case_fbf33b7a4eb4_aRequestWithoutCmcdDataIsNotNotified() {
        resolve("http://example.com/seg1.m4s", mapOf("Accept" to "*/*"))
        assertTrue(notifications.isEmpty())
    }

    // The session identifier that the player adds to a request (clause 10.1A) is CMCD data that was generated for it
    @Test
    fun case_fbf33b7a4eb4_theSessionIdentifierThatIsAddedToARequestIsCmcdData() {
        adapter.configureCmcd(emptyList(), "sid-1", null, emptyMap())
        adapter.setCmcdUseQueryParameters(true)
        val resolved = resolve("http://example.com/seg1.m4s")
        assertEquals("sid=\"sid-1\"", resolved.httpRequestHeaders["CMCD-Session"])
        assertEquals(listOf(Events.CMCD_DATA_GENERATED), notifications.map { it.event })
    }

    @Test
    fun case_fbf33b7a4eb4_aHeaderThatIsNotCmcdIsNoCmcdData() {
        assertFalse(ExoPlayerAdapter.carriesCmcdData(DataSpec.Builder().setUri(Uri.parse("http://example.com/a")).setHttpRequestHeaders(mapOf("CMCDX" to "1", "X-CMCD-Request" to "1")).build()))
        assertTrue(ExoPlayerAdapter.carriesCmcdData(DataSpec.Builder().setUri(Uri.parse("http://example.com/a")).setHttpRequestHeaders(mapOf("cmcd-object" to "ot=v")).build()))
    }
}
