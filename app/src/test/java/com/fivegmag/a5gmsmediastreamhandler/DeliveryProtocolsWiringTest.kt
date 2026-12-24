package com.fivegmag.a5gmsmediastreamhandler

import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.DeliveryProtocols
import com.fivegmag.a5gmscommonlibrary.session.HostRecord
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.controller.SessionController
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * ProjectTrackers issues 154, 180, 200 and 404, cases 09c6e68dfd22, c1fbb3cc9138, b240ebae6490 and 93f0f1ce52c1: the content delivery protocols of the
 * playback request (the delivery-protocol parameters of the 3GPP Service URL, which the Media Session Handler puts in it) and those of the
 * application (desiredContentDeliveryConfiguration of the Media Player configuration) reach the Media Player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeliveryProtocolsWiringTest {
    private val adapter: IExoPlayerAdapter = mockk(relaxed = true)
    private val controller = SessionController(RuntimeEnvironment.getApplication(), adapter, mockk<OutgoingMessageHandler>(relaxed = true))

    private fun trigger(protocols: List<String>?) = controller.handleTriggerPlayback(
        PlaybackRequest(ArrayList(), ConsumptionRequest(), ArrayList(), "s", deliveryProtocols = protocols?.let { ArrayList(it) })
    )

    @Test
    fun case_09c6e68dfd22_theProtocolsOfTheServiceUrlReachTheMediaPlayerInTheOrderOfTheUrl() {
        trigger(listOf(DeliveryProtocols.HTTP_3, DeliveryProtocols.HTTP_2, DeliveryProtocols.HTTP_1_1))
        verify(exactly = 1) { adapter.setDeliveryProtocols(listOf(DeliveryProtocols.HTTP_3, DeliveryProtocols.HTTP_2, DeliveryProtocols.HTTP_1_1)) }
    }

    @Test
    fun case_c1fbb3cc9138_aPlaybackWithoutProtocolsLeavesTheMediaPlayerWithoutAPreference() {
        trigger(listOf(DeliveryProtocols.HTTP_1_1))
        trigger(null)
        verifyOrder {
            adapter.setDeliveryProtocols(listOf(DeliveryProtocols.HTTP_1_1))
            adapter.setDeliveryProtocols(null)
        }
    }

    @Test
    fun case_93f0f1ce52c1_theApplicationGivesTheDesiredProtocolsAtTheMediaPlayerConfiguration() {
        controller.setApplicationDeliveryProtocols(listOf(DeliveryProtocols.HTTP_2))
        verify(exactly = 1) { adapter.setDeliveryProtocols(listOf(DeliveryProtocols.HTTP_2)) }
    }

    @Test
    fun case_93f0f1ce52c1_theApplicationStaysWhenAPlaybackRequestGivesNone() {
        controller.setApplicationDeliveryProtocols(listOf(DeliveryProtocols.HTTP_2))
        trigger(null)
        verify(exactly = 2) { adapter.setDeliveryProtocols(listOf(DeliveryProtocols.HTTP_2)) }
    }

    @Test
    fun case_b240ebae6490_theServiceUrlTakesPrecedenceOverTheApplication() {
        controller.setApplicationDeliveryProtocols(listOf(DeliveryProtocols.HTTP_2))
        trigger(listOf(DeliveryProtocols.HTTP_1_1))
        verify(exactly = 1) { adapter.setDeliveryProtocols(listOf(DeliveryProtocols.HTTP_1_1)) }
    }

    // ProjectTrackers issue 149, case c984117586d2: the record of the Media Session Handler for the host name of the Media Entry Point reaches the Media Player,
    // for this playback only
    @Test
    fun case_c984117586d2_theRecordsOfThePlaybackRequestReachTheMediaPlayerForThatPlaybackOnly() {
        val records = arrayListOf(HostRecord("media.example", arrayListOf("192.0.2.10")))
        controller.handleTriggerPlayback(PlaybackRequest(ArrayList(), ConsumptionRequest(), ArrayList(), "s", hostRecords = records))
        controller.handleTriggerPlayback(PlaybackRequest(ArrayList(), ConsumptionRequest(), ArrayList(), "s"))
        verifyOrder {
            adapter.setHostRecords(records)
            adapter.setHostRecords(null)
        }
    }
}
