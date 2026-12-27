package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DrmSessionManager
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Content protection of the 5GMSd Client (TS 26.501 V19.4.0 clause 5.14.2, steps 18 to 25): the 5GMSd-Aware Application gives the Media Player the DRM
 * configuration and the authorization tokens, the Media Player is configured so that a DRM session requests the licenses at reference point M13d with
 * the tokens, and the encrypted samples are handed to the DRM Client by the player. The tests read the MediaItem that the Media Player is given; that a
 * license server answers, and that a DRM client decrypts, can only be observed on a device with a License Server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class DrmConfigurationTest {
    private val manifest = "https://media.example/protected/manifest.mpd"
    private val licenseServer = "https://license.example/acquire"
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val adapter = ExoPlayerAdapter().also {
        it.javaClass.getDeclaredField("playerInstance").also { f -> f.isAccessible = true }.set(it, player)
        it.javaClass.getDeclaredField("playerListener").also { f -> f.isAccessible = true }.set(it, mockk<ExoPlayerListener>(relaxed = true))
    }

    private fun attachedItem(): MediaItem {
        adapter.attach(manifest, ContentTypes.DASH)
        val item = slot<MediaItem>()
        verify { player.setMediaItem(capture(item)) }
        return item.captured
    }

    // step 18: "The Application provides the tokens to the Media Access Client and the DRM Client."
    @Test
    fun case_84156add5ff4_theApplicationProvidesTheAuthorizationTokensAndTheyAreSentWithTheLicenseRequest() {
        adapter.setDrmConfiguration(DrmConfiguration(C.WIDEVINE_UUID, licenseServer))
        adapter.setDrmAuthorizationTokens(mapOf("Authorization" to "Bearer token-of-the-application"))
        val drm = attachedItem().localConfiguration!!.drmConfiguration!!
        assertEquals("Bearer token-of-the-application", drm.licenseRequestHeaders["Authorization"])
    }

    @Test
    fun case_84156add5ff4_theHeadersOfTheConfigurationAndTheTokensAreBothSent() {
        adapter.setDrmConfiguration(DrmConfiguration(C.WIDEVINE_UUID, licenseServer, mapOf("X-Tenant" to "radio-1", "Authorization" to "stale")))
        adapter.setDrmAuthorizationTokens(mapOf("Authorization" to "Bearer fresh"))
        val drm = attachedItem().localConfiguration!!.drmConfiguration!!
        assertEquals("radio-1", drm.licenseRequestHeaders["X-Tenant"])
        // the token that the application gives for a header is the one that is sent
        assertEquals("Bearer fresh", drm.licenseRequestHeaders["Authorization"])
    }

    @Test
    fun case_84156add5ff4_tokensWithoutAConfigurationLeaveThePlaybackWithoutDrm() {
        adapter.setDrmAuthorizationTokens(mapOf("Authorization" to "Bearer t"))
        assertNull(attachedItem().localConfiguration!!.drmConfiguration)
    }

    // step 20: licenses are requested from the license server, one or several, using key identifiers (which the manifest and the media name)
    @Test
    fun case_d3aa56845075_theMediaItemNamesTheLicenseServerAndTheDrmSystem() {
        adapter.setDrmConfiguration(DrmConfiguration(C.WIDEVINE_UUID, licenseServer))
        val drm = attachedItem().localConfiguration!!.drmConfiguration!!
        assertEquals(C.WIDEVINE_UUID, drm.scheme)
        assertEquals(licenseServer, drm.licenseUri.toString())
    }

    // the license server may instead be the one that the ContentProtection element of the manifest names
    @Test
    fun case_d3aa56845075_withoutALicenseServerTheOneOfTheManifestApplies() {
        adapter.setDrmConfiguration(DrmConfiguration(C.PLAYREADY_UUID))
        val drm = attachedItem().localConfiguration!!.drmConfiguration!!
        assertEquals(C.PLAYREADY_UUID, drm.scheme)
        assertNull(drm.licenseUri)
    }

    // "requests one or several licenses": a DRM session for each key identifier when the application says that the content has several keys
    @Test
    fun case_d3aa56845075_severalLicensesForSeveralKeyIdentifiersNeedOneSessionForEach() {
        adapter.setDrmConfiguration(DrmConfiguration(C.WIDEVINE_UUID, licenseServer, multiSession = true))
        assertTrue(attachedItem().localConfiguration!!.drmConfiguration!!.multiSession)
    }

    @Test
    fun case_d3aa56845075_aConfigurationThatWasWithdrawnLeavesTheNextPlaybackWithoutDrm() {
        adapter.setDrmConfiguration(DrmConfiguration(C.WIDEVINE_UUID, licenseServer))
        adapter.setDrmConfiguration(null)
        assertNull(attachedItem().localConfiguration!!.drmConfiguration)
    }

    // the media player: "A function using the Media Platform and the DRM system to play back encrypted content"
    @Test
    fun case_34f7c31f1383_withoutTheConfigurationThePlayerBuildsNoDrmSessionAsBefore() {
        val item = attachedItem()
        assertEquals(androidx.media3.common.MimeTypes.APPLICATION_MPD, item.localConfiguration!!.mimeType)
        assertNull(item.localConfiguration!!.drmConfiguration)
        assertSame(DrmSessionManager.DRM_UNSUPPORTED, DefaultDrmSessionManagerProvider().get(item))
    }

    // step 25: the samples of the encrypted segments are handed to a DRM Client: a DRM session manager exists for an item that has a DRM configuration
    @Test
    fun case_4e035805bcaa_thePlayerBuildsADrmSessionForTheConfiguredItem() {
        adapter.setDrmConfiguration(DrmConfiguration(C.WIDEVINE_UUID, licenseServer))
        val item = attachedItem()
        assertNotNull(item.localConfiguration!!.drmConfiguration)
        assertNotSame(DrmSessionManager.DRM_UNSUPPORTED, DefaultDrmSessionManagerProvider().get(item))
    }
}
