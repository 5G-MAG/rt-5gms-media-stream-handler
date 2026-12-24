package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Message
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.controller.IConsumptionReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.IQoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.ISessionController
import com.fivegmag.a5gmsmediastreamhandler.controller.SessionController
import com.fivegmag.a5gmsmediastreamhandler.service.IncomingMessageHandler
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.greenrobot.eventbus.EventBus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Downlink media streaming via MBS: "If the 5GMSd service is currently available as an MBS User Service, the 5GMSd Client forwards the manifest request to
 * the Media Server in the MBSTF Client via reference point MBS-7; otherwise, it forwards the request to the 5GMSd AS via reference point M4d" (TS 26.512
 * V19.3.0 clause 4.14, whose NOTE leaves the dynamic handling to the implementation). The Media Session Handler tells where the manifest is served now
 * (UPDATE_MANIFEST_LOCATION) and the Media Player requests it from there (cases df4767aa0e95 of ProjectTrackers issue 134 and ec02de0295f3 of issue 128).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ManifestLocationTest {
    private val asManifest = "https://media.example/live/manifest.mpd"
    private val hostedManifest = "http://127.0.0.1:8080/content/live/manifest.mpd"
    private val segment = "https://media.example/live/seg1.m4s"

    private val adapter = ExoPlayerAdapter()

    private fun resolve(uri: String): String = adapter.resolveMediaRequest(DataSpec.Builder().setUri(Uri.parse(uri)).build()).uri.toString()

    @Test
    fun case_df4767aa0e95_withoutAnUpdateTheRequestsGoWhereTheyWereAimed() {
        assertEquals(asManifest, resolve(asManifest))
        assertEquals(hostedManifest, resolve(hostedManifest))
    }

    // the service becomes available as an MBS User Service: the manifest request that the player aims at the 5GMSd AS goes to the Media Server in the MBSTF Client
    @Test
    fun case_ec02de0295f3_theManifestRequestGoesToTheMbsClientWhileTheServiceIsAnMbsUserService() {
        adapter.setManifestLocation(asManifest, hostedManifest)
        assertEquals(hostedManifest, resolve(asManifest))
        assertEquals(hostedManifest, resolve(hostedManifest))
    }

    // otherwise it goes to the 5GMSd AS, also when the player was started with the hosted manifest
    @Test
    fun case_df4767aa0e95_theManifestRequestGoesToTheMediaAsWhenTheServiceLeavesMbs() {
        adapter.setManifestLocation(asManifest, hostedManifest)
        adapter.setManifestLocation(asManifest, null)
        assertEquals(asManifest, resolve(asManifest))
        assertEquals(asManifest, resolve(hostedManifest))
    }

    // the session started on the manifest that the MBS Client hosts and the service leaves MBS: the player still aims at the hosted URL, which it was given
    @Test
    fun case_df4767aa0e95_aPlayerThatStartedOnTheHostedManifestGoesBackToTheMediaAsWhenTheServiceLeavesMbs() {
        adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.set(adapter, mockk<ExoPlayer>(relaxed = true))
        adapter.javaClass.getDeclaredField("playerListener").also { it.isAccessible = true }.set(adapter, mockk<ExoPlayerListener>(relaxed = true))
        adapter.attach(hostedManifest, ContentTypes.DASH)
        adapter.setManifestLocation(asManifest, null)
        assertEquals(asManifest, resolve(hostedManifest))
    }

    // only the manifest is forwarded: the media segments are requested as the manifest names them
    @Test
    fun case_df4767aa0e95_otherRequestsAreLeftAlone() {
        adapter.setManifestLocation(asManifest, hostedManifest)
        assertEquals(segment, resolve(segment))
    }

    @Test
    fun case_df4767aa0e95_aNewPlaybackStartsWithoutTheLocationOfTheEarlierOne() {
        adapter.setManifestLocation(asManifest, hostedManifest)
        adapter.setManifestLocation(null, null)
        assertEquals(asManifest, resolve(asManifest))
    }

    // ---- the message of the Media Session Handler reaches the Media Player

    private val player = mockk<IExoPlayerAdapter>(relaxed = true).also { every { it.eventBus } returns EventBus.builder().build() }
    private val sessionController = SessionController(RuntimeEnvironment.getApplication(), player, mockk<OutgoingMessageHandler>(relaxed = true))

    @Test
    fun case_df4767aa0e95_theSessionControllerGivesThePlayerTheLocation() {
        sessionController.handleTriggerPlayback(PlaybackRequest(ArrayList(), ConsumptionRequest(), ArrayList(), "msid", "session-1"))
        sessionController.handleManifestLocationUpdate("session-1", asManifest, hostedManifest)
        verify(exactly = 1) { player.setManifestLocation(asManifest, hostedManifest) }
    }

    // the Media Player serves one media delivery session: the location of another session is not for it
    @Test
    fun case_df4767aa0e95_theLocationOfAnotherMediaDeliverySessionIsIgnored() {
        sessionController.handleTriggerPlayback(PlaybackRequest(ArrayList(), ConsumptionRequest(), ArrayList(), "msid", "session-1"))
        sessionController.handleManifestLocationUpdate("session-2", asManifest, hostedManifest)
        verify(exactly = 0) { player.setManifestLocation(asManifest, hostedManifest) }
    }

    @Test
    fun case_ec02de0295f3_theMessageOfTheMediaSessionHandlerReachesTheSessionController() {
        val session = mockk<ISessionController>(relaxed = true)
        val handler = IncomingMessageHandler()
        handler.initialize(mockk<IConsumptionReportingController>(relaxed = true), mockk<IQoEMetricsReportingController>(relaxed = true), session)
        val bundle = Bundle()
        bundle.putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "session-1")
        bundle.putString(SessionHandlerBundleKeys.MANIFEST_URL, asManifest)
        bundle.putString(SessionHandlerBundleKeys.HOSTED_MANIFEST_URL, hostedManifest)
        val message = Message.obtain(null, SessionHandlerMessageTypes.UPDATE_MANIFEST_LOCATION)
        message.data = bundle
        handler.getIncomingMessenger().send(message)
        shadowOf(Looper.getMainLooper()).idle()
        verify(exactly = 1) { session.handleManifestLocationUpdate("session-1", asManifest, hostedManifest) }
    }

    // the service is no longer an MBS User Service: the message has no hosted manifest
    @Test
    fun case_df4767aa0e95_aMessageWithoutAHostedManifestSaysTheManifestIsAtTheMediaAs() {
        val session = mockk<ISessionController>(relaxed = true)
        val handler = IncomingMessageHandler()
        handler.initialize(mockk<IConsumptionReportingController>(relaxed = true), mockk<IQoEMetricsReportingController>(relaxed = true), session)
        val bundle = Bundle()
        bundle.putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "session-1")
        bundle.putString(SessionHandlerBundleKeys.MANIFEST_URL, asManifest)
        val message = Message.obtain(null, SessionHandlerMessageTypes.UPDATE_MANIFEST_LOCATION)
        message.data = bundle
        handler.getIncomingMessenger().send(message)
        shadowOf(Looper.getMainLooper()).idle()
        verify(exactly = 1) { session.handleManifestLocationUpdate("session-1", asManifest, null) }
    }
}
