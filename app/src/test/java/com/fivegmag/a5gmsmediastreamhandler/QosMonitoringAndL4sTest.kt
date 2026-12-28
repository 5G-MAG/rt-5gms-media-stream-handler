package com.fivegmag.a5gmsmediastreamhandler

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerCapabilities
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerEvents
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.QosMonitoringReport
import com.fivegmag.a5gmsmediastreamhandler.player.L4sEcnMarkingEnabler
import com.fivegmag.a5gmsmediastreamhandler.player.QosMonitoringResultsConsumer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Dynamic Policy notifications at reference point M11d, as a Media Stream Handler embedded in an application meets them (TS 26.510 clause 5.4.3):
 * the notifications that the Media Session Handler sends to the Media Access Function and the capabilities that make the Media Session Handler send them.
 * The Media Session Handler is a stand-in that sends and collects the messages (see MediaSessionHandlerHarness).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class QosMonitoringAndL4sTest {
    private val harness = MediaSessionHandlerHarness().start()
    private val adapter = harness.adapter

    @After
    fun tearDown() = harness.stop()

    private fun notification(event: String, mediaDeliverySessionId: String, extra: Bundle.() -> Unit = {}): Bundle = Bundle().apply {
        putString(SessionHandlerBundleKeys.EVENT, event)
        putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, mediaDeliverySessionId)
        extra()
    }

    private fun capabilitiesAnswered(): List<String> {
        val before = harness.sent(SessionHandlerMessageTypes.GET_PLAYER_CAPABILITIES_REPLY).size
        harness.send(
            SessionHandlerMessageTypes.GET_PLAYER_CAPABILITIES,
            Bundle().apply { putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "s1") }
        )
        val replies = harness.sent(SessionHandlerMessageTypes.GET_PLAYER_CAPABILITIES_REPLY)
        assertEquals("the Media Session Handler is answered once", before + 1, replies.size)
        return replies.last().getStringArrayList(SessionHandlerBundleKeys.CAPABILITIES)!!
    }

    private val results = QosMonitoringReport(ulDelays = arrayListOf(12, 14), dlDelays = arrayListOf(9), rtDelays = arrayListOf(21), dlDataRate = "5 Mbps")

    private fun resultsNotification(): Bundle = notification(SessionHandlerEvents.DynamicPolicy.QOS_MONITORING_RESULTS, "s1") {
        putParcelable(SessionHandlerBundleKeys.QOS_MONITORING_RESULTS, results)
    }

    // TS 26.510 clause 5.4.3: "If the Media Access Function is capable of consuming QoS monitoring results, it shall subscribe to receive notifications
    // from the Media Session Handler at reference point M11 concerning successful instantiation of Policy Templates that have QoS monitoring enabled."
    // The subscription is the capability that the Media Session Handler interrogates (TS 26.501 clause 4.2.2, TS 26.512 clause 4.7.3): a Media Player
    // that consumes the results declares CAPABILITY_QOS, the one that does not consume them does not. TS 26.512 clause 12.2.1: "3) The ability to configure
    // certain parameters on the Media Player using methods exposed at reference point M11d. For details see clause 13." The interrogation is one of those
    // methods that the Media Session Handler is given at M11d
    @Test
    fun case_a750cb9b28e2_708c50eb7d3c_aMediaPlayerThatConsumesQosMonitoringResultsDeclaresTheCapabilityAndOneThatDoesNotLeavesItOut() {
        assertTrue(capabilitiesAnswered().isEmpty())
        adapter.setQosMonitoringResultsConsumer { _, _ -> }
        assertEquals(listOf(MediaPlayerCapabilities.CAPABILITY_QOS), capabilitiesAnswered())
        adapter.setQosMonitoringResultsConsumer(null)
        assertTrue(capabilitiesAnswered().isEmpty())
    }

    // TS 26.512 clause 4.9.3 and TS 26.510 clause 5.4.3: the Media Player that is capable of consuming QoS monitoring results subscribes to the
    // QOS_MONITORING_RESULTS notifications of the Media Session Handler at M11d: it declares the capability, and the results are delivered to its consumer
    @Test
    fun case_cbd3e87085b2_aMediaPlayerThatCanConsumeTheResultsDeclaresItAndReceivesTheResultsNotifiedAtM11() {
        val received = ArrayList<Pair<String?, QosMonitoringReport?>>()
        adapter.setQosMonitoringResultsConsumer { session, report -> received.add(session to report) }
        assertTrue(MediaPlayerCapabilities.CAPABILITY_QOS in capabilitiesAnswered())
        harness.send(SessionHandlerMessageTypes.NOTIFICATION_EVENT, resultsNotification())
        assertEquals(listOf<Pair<String?, QosMonitoringReport?>>("s1" to results), received)
    }

    // "On receipt of such a confirmation, the Media Access Function shall subscribe to receive notifications from the Media Session Handler at reference
    // point M11 concerning the QoS monitoring results." QOS_MONITORING_ENABLED is the confirmation; the results that follow reach the consumer, and a
    // Media Player without a consumer receives no results at its consumer
    @Test
    fun case_14a8efd4b8b1_afterTheConfirmationTheQosMonitoringResultsNotifiedByTheMediaSessionHandlerReachTheMediaPlayer() {
        val received = ArrayList<QosMonitoringReport?>()
        adapter.setQosMonitoringResultsConsumer { _, report -> received.add(report) }
        harness.send(SessionHandlerMessageTypes.NOTIFICATION_EVENT, notification(SessionHandlerEvents.DynamicPolicy.QOS_MONITORING_ENABLED, "s1"))
        assertTrue("the confirmation carries no results", received.isEmpty())
        harness.send(SessionHandlerMessageTypes.NOTIFICATION_EVENT, resultsNotification())
        harness.send(
            SessionHandlerMessageTypes.NOTIFICATION_EVENT,
            notification(SessionHandlerEvents.DynamicPolicy.QOS_MONITORING_RESULTS, "s1") {
                putParcelable(SessionHandlerBundleKeys.QOS_MONITORING_RESULTS, QosMonitoringReport(dlDelays = arrayListOf(30)))
            }
        )
        assertEquals(listOf<QosMonitoringReport?>(results, QosMonitoringReport(dlDelays = arrayListOf(30))), received)
    }

    // "The Media Access Function may use the provided QoS monitoring results to adjust its media delivery behaviour at reference point M4." The results are
    // given as the Media Session Handler sent them (the delays, data rates and congestion information of QosMonitoringReport), so the consumer can adjust
    // what it requests at M4d; the library itself adapts nothing
    @Test
    fun case_51568fcc4b27_theConsumerGetsTheResultsWithAllTheirPropertiesToAdjustTheMediaDelivery() {
        var given: QosMonitoringReport? = null
        adapter.setQosMonitoringResultsConsumer { _, report -> given = report }
        val full = QosMonitoringReport(
            ulDelays = arrayListOf(1), dlDelays = arrayListOf(2), rtDelays = arrayListOf(3), pdmf = true,
            ulDataRate = "1 Mbps", dlDataRate = "9 Mbps", ulAggrDataRate = "2 Mbps", dlAggrDataRate = "10 Mbps", ulConInfo = 4, dlConInfo = 7
        )
        harness.send(
            SessionHandlerMessageTypes.NOTIFICATION_EVENT,
            notification(SessionHandlerEvents.DynamicPolicy.QOS_MONITORING_RESULTS, "s1") { putParcelable(SessionHandlerBundleKeys.QOS_MONITORING_RESULTS, full) }
        )
        assertEquals(full, given)
    }

    // Step 11 of the procedure: the Media Stream Handler may use the notified results to modify its behaviour, for example the monitored packet latency
    // (the delays) to decide when to request the next segment and the congestion status (the congestion information) to change the bit rate
    @Test
    fun case_5ff902955738_theMonitoredPacketLatencyAndTheCongestionStatusReachTheConsumerThatAdaptsTheBitRate() {
        val adaptations = ArrayList<String>()
        adapter.setQosMonitoringResultsConsumer { _, report ->
            // what a consumer does with the results: the congestion status drives the bit rate, the packet latency the time of the next request
            adaptations.add("congestion=${report?.dlConInfo};latency=${report?.dlDelays?.max()}")
        }
        harness.send(
            SessionHandlerMessageTypes.NOTIFICATION_EVENT,
            notification(SessionHandlerEvents.DynamicPolicy.QOS_MONITORING_RESULTS, "s1") {
                putParcelable(SessionHandlerBundleKeys.QOS_MONITORING_RESULTS, QosMonitoringReport(dlDelays = arrayListOf(18, 25), dlConInfo = 9))
            }
        )
        assertEquals(listOf("congestion=9;latency=25"), adaptations)
        assertTrue(MediaPlayerCapabilities.CAPABILITY_QOS in capabilitiesAnswered())
    }

    // TS 26.510 clause 5.4.3: "If the Media Access Function supports an L4S protocol stack, it shall subscribe to receive notifications from the Media
    // Session Handler at reference point M11 concerning successful instantiation of Policy Templates that have ECN marking for L4S functionality enabled."
    // The Media Player that has an L4S stack declares CAPABILITY_L4S, and the L4S_ENABLED notification then reaches the code that enables ECN marking
    @Test
    fun case_787cebd58b58_aMediaPlayerWithAnL4sStackDeclaresTheCapabilityAndGetsTheL4sEnabledNotification() {
        val enabledFor = ArrayList<String?>()
        adapter.setL4sEcnMarkingEnabler(L4sEcnMarkingEnabler { enabledFor.add(it) })
        assertEquals(listOf(MediaPlayerCapabilities.CAPABILITY_L4S), capabilitiesAnswered())
        harness.send(SessionHandlerMessageTypes.NOTIFICATION_EVENT, notification(SessionHandlerEvents.DynamicPolicy.L4S_ENABLED, "s1"))
        assertEquals(listOf<String?>("s1"), enabledFor)
    }

    // TS 26.501 clause 4.2.3: "The 5GMSd Client should not instantiate this Policy Template unless it supports L4S." The
    // Media Stream Handler tells the Media Session Handler, which instantiates the Policy Template, whether it supports L4S: it does not declare
    // CAPABILITY_L4S while it has no L4S-capable stack (the Media3 HTTP stack neither marks nor reads ECN), and declares it once one is present
    @Test
    fun case_49582860e74b_theCapabilityL4sIsDeclaredOnlyForAMediaPlayerThatSupportsL4s() {
        assertTrue("without an L4S stack the capability is not declared", MediaPlayerCapabilities.CAPABILITY_L4S !in capabilitiesAnswered())
        assertTrue(adapter.capabilities.isEmpty())
        adapter.setL4sTransportStackPresent(true)
        assertEquals(listOf(MediaPlayerCapabilities.CAPABILITY_L4S), capabilitiesAnswered())
        adapter.setL4sTransportStackPresent(false)
        assertTrue(MediaPlayerCapabilities.CAPABILITY_L4S !in capabilitiesAnswered())
    }

    // TS 26.501 clause 4.2.2: "When a QoS monitoring configuration is present in the Policy Template, the 5GMSd Client may enable the monitoring of the
    // QoS parameters listed in that configuration." The 5GMSd Client enables it by being capable of consuming the results (CAPABILITY_QOS); the Media
    // Session Handler selects such a Policy Template only for a Media Player that declares it
    @Test
    fun case_cfcb64bf777e_theClientThatMayEnableQosMonitoringDeclaresItsCapabilityToConsumeTheResults() {
        assertTrue(adapter.capabilities.isEmpty())
        adapter.setQosMonitoringResultsConsumer { _, _ -> }
        assertEquals(listOf(MediaPlayerCapabilities.CAPABILITY_QOS), adapter.capabilities)
        assertEquals(listOf(MediaPlayerCapabilities.CAPABILITY_QOS), capabilitiesAnswered())
    }
}
