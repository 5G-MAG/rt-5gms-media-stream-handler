package com.fivegmag.a5gmsmediastreamhandler

import android.content.Context
import android.net.ConnectivityManager
import android.os.Bundle
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoNr
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaLoadData
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.eventbus.CellInfoUpdatedEvent
import com.fivegmag.a5gmscommonlibrary.eventbus.DownstreamFormatChangedEvent
import com.fivegmag.a5gmscommonlibrary.eventbus.PlaybackStateChangedEvent
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.ServiceListEntry
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.annotation.Config

/**
 * The conditions that make the Media Stream Handler produce a consumption report (TS 26.510 clause 5.3.6.1: "If the consumption reporting procedure is
 * activated, the consumption reporting entity shall produce and submit a consumption report to the Media AF using the procedure specified in clause
 * 5.3.6.2 when any of the following conditions are met:"), as an application that embeds the Media Stream Handler meets them: the player moves through its states, the Media Session Handler asks for a report,
 * the UE changes cell. The Media Session Handler is a stand-in (see MediaSessionHandlerHarness); the report is the CONSUMPTION_REPORT message that the
 * Media Stream Handler sends it, which it submits to the Media AF.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ConsumptionReportingTriggersTest {
    private val harness = MediaSessionHandlerHarness().start()
    private val bus get() = harness.adapter.getExoPlayerAdapter().eventBus
    private val mapper = ObjectMapper()

    @After
    fun tearDown() = harness.stop()

    private fun startPlayback(locationReporting: Boolean = false, mediaAttached: Boolean = true, accessReporting: Boolean = false) {
        if (mediaAttached) harness.attached("http://5gmsd.example/live/manifest.mpd")
        val request = PlaybackRequest(ArrayList(), ConsumptionRequest(accessReporting = accessReporting, locationReporting = locationReporting), ArrayList(), "stream-1", "mds-1")
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", request) })
    }

    private fun representationSelected(id: String, mimeType: String = "video/mp4") {
        val format = Format.Builder().setId(id).setContainerMimeType(mimeType).build()
        bus.post(DownstreamFormatChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), MediaLoadData(1, 2, format, 0, null, 0L, 0L)))
    }

    private fun playerState(state: String) = bus.post(PlaybackStateChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), state))

    private fun reports(): List<JsonNode> =
        harness.sent(SessionHandlerMessageTypes.CONSUMPTION_REPORT).map { mapper.readTree(it.getString("consumptionReport")) }

    private fun units(report: JsonNode): List<JsonNode> = report.get("consumptionReportingUnits").toList()

    private fun askForReport(locationReporting: Boolean = false) = harness.send(
        SessionHandlerMessageTypes.GET_CONSUMPTION_REPORT,
        Bundle().apply { putParcelable("consumptionRequest", ConsumptionRequest(locationReporting = locationReporting)) }
    )

    private fun cell(nci: Long): CellInfo {
        val identity = mockk<CellIdentityNr>(relaxed = true).also {
            every { it.mccString } returns "001"
            every { it.mncString } returns "01"
            every { it.nci } returns nci
        }
        return mockk<CellInfoNr>(relaxed = true).also {
            every { it.cellIdentity } returns identity
            every { it.isRegistered } returns true
            every { it.cellConnectionStatus } returns CellInfo.CONNECTION_PRIMARY_SERVING
        }
    }

    // "- At the end of consumption of a media item in a media delivery session." (TS 26.510 clause 5.3.6.1) The media item ends when the player
    // reaches the end of the media; the report of that moment is the final report, whose last unit "describes the last media consumed"
    // TS 26.501 clause 5.10.3, step 18: the Media Session Handler may send final consumption reports to the 5GMSd AF; the report of the end of the media is the one that the Media Stream Handler gives it for that (the same final report as step 15 of clause 5.6.1)
    @Test
    fun case_0ba9937733cb_bf56ef14b121_e3f56402fdb6_8d8afb58bfcf_6c14ca53a75c_aReportIsSentWhenTheMediaEndsAndItsLastUnitIsTheLastMediaConsumed() {
        startPlayback()
        representationSelected("v1")
        playerState(PlayerStates.PLAYING)
        representationSelected("v2")
        assertTrue("nothing is sent while the media plays", reports().isEmpty())
        playerState(PlayerStates.ENDED)
        val report = reports().single()
        assertEquals(listOf("v1", "v2"), units(report).map { it.get("mediaConsumed").asText() })
        assertEquals("v2", units(report).last().get("mediaConsumed").asText())
    }

    // "Stop of 5GMS consumption of a Downlink Streaming session" (TS 26.501 clause 5.6.3): the player that is stopped after it played ends the
    // consumption (the state IDLE), and a player that never played has no consumption to report
    // TS 26.501 clause 5.10.3, step 18: the final consumption report is given to the Media Session Handler when the player is stopped after it played
    @Test
    fun case_38dc0eb3176f_e3f56402fdb6_8d8afb58bfcf_6c14ca53a75c_theStopOfThePlayerAfterItPlayedSendsAReportAndAPlayerThatNeverPlayedSendsNone() {
        startPlayback()
        representationSelected("v1")
        playerState(PlayerStates.IDLE)
        assertTrue("a player that did not play reports nothing when it is stopped", reports().isEmpty())
        playerState(PlayerStates.PLAYING)
        playerState(PlayerStates.IDLE)
        assertEquals(listOf("v1"), units(reports().single()).map { it.get("mediaConsumed").asText() })
    }

    // "- Upon determining the need to report ongoing 5GMS consumption": the Media Session Handler determines the need (the reporting interval of the
    // configuration runs out) and asks the Media Stream Handler, which produces and sends the report at once; the unit of the media still being consumed
    // is repeated with the same start time in the next report (TS 26.510 clause 5.3.6.1)
    @Test
    fun case_5df6e41cad01_a22f09ec1bba_aRequestForTheOngoingConsumptionIsAnsweredAtOnceAndTheUnitInProgressKeepsItsStartTime() {
        startPlayback()
        representationSelected("v1")
        playerState(PlayerStates.PLAYING)
        askForReport()
        assertEquals("the report is sent at once", 1, reports().size)
        askForReport()
        val (first, second) = reports().map { units(it).single() }
        assertEquals("v1", first.get("mediaConsumed").asText())
        assertEquals(first.get("startTime").asText(), second.get("startTime").asText())
        assertTrue(second.get("duration").asInt() >= first.get("duration").asInt())
    }

    // "- At the start of consumption of a media item in a media delivery session." The Media Session Handler asks for a report when the media starts to
    // be consumed; the report of that moment holds the unit that has just started, with its start time and the media that it consumes
    @Test
    fun case_3f178df927b5_cf4a3480eb25_theReportAskedForAtTheStartOfConsumptionHoldsTheUnitThatHasJustStarted() {
        startPlayback()
        representationSelected("v1")
        playerState(PlayerStates.READY)
        askForReport()
        val unit = units(reports().single()).single()
        assertEquals("v1", unit.get("mediaConsumed").asText())
        assertTrue(unit.get("startTime").asText().isNotEmpty())
        assertEquals(0, unit.get("duration").asInt())
    }

    // The Media Stream Handler also reports the consumption of the media item that is replaced before it starts the next one: the report is sent before
    // the Media Session Handler is asked to start the next media delivery session
    @Test
    fun case_3f178df927b5_cf4a3480eb25_theMediaThatIsReplacedIsReportedBeforeTheNextOneIsStarted() {
        startPlayback()
        representationSelected("v1")
        playerState(PlayerStates.PLAYING)
        harness.adapter.initializePlaybackByServiceListEntry(ServiceListEntry("service-2", "Second", null))
        val order = harness.sentTypes()
        val reportAt = order.indexOf(SessionHandlerMessageTypes.CONSUMPTION_REPORT)
        val startAt = order.indexOf(SessionHandlerMessageTypes.START_PLAYBACK_BY_SERVICE_LIST_ENTRY_MESSAGE)
        assertTrue("the report is sent", reportAt >= 0)
        assertTrue("the next item is started", startAt >= 0)
        assertTrue("the report comes first", reportAt < startAt)
        assertEquals(listOf("v1"), units(reports().single()).map { it.get("mediaConsumed").asText() })
    }

    @Test
    fun case_3f178df927b5_cf4a3480eb25_withoutMediaBeingPlayedNothingIsReportedWhenTheNextItemStarts() {
        startPlayback(mediaAttached = false)
        harness.adapter.initializePlaybackByServiceListEntry(ServiceListEntry("service-2", "Second", null))
        assertTrue(harness.sent(SessionHandlerMessageTypes.CONSUMPTION_REPORT).isEmpty())
        assertEquals(1, harness.sent(SessionHandlerMessageTypes.START_PLAYBACK_BY_SERVICE_LIST_ENTRY_MESSAGE).size)
    }

    // "On detecting a location change during a media delivery session, if the locationReporting property in the Client Consumption Reporting
    // Configuration is set to true." The first location that the UE is known at is no change; the move to another cell is, and the report that is sent
    // at once holds both locations in the unit
    @Test
    fun case_cc071a2eb7bb_ab89386f1d0c_aMoveToAnotherCellSendsAReportAtOnceWhenLocationReportingIsRequested() {
        startPlayback(locationReporting = true)
        representationSelected("v1")
        bus.post(CellInfoUpdatedEvent(mutableListOf(cell(1000))))
        assertTrue("the first location is no change", reports().isEmpty())
        bus.post(CellInfoUpdatedEvent(mutableListOf(cell(1001))))
        val locations = units(reports().single()).single().get("locations")
        assertEquals(listOf("001011000", "001011001"), locations.map { it.get("location").asText() })
        assertEquals(listOf("NCGI", "NCGI"), locations.map { it.get("locationIdentifierType").asText() })
    }

    @Test
    fun case_cc071a2eb7bb_ab89386f1d0c_aMoveToAnotherCellSendsNothingWhenLocationReportingIsNotRequested() {
        startPlayback(locationReporting = false)
        representationSelected("v1")
        bus.post(CellInfoUpdatedEvent(mutableListOf(cell(1000))))
        bus.post(CellInfoUpdatedEvent(mutableListOf(cell(1001))))
        assertTrue(reports().isEmpty())
    }

    // the platform tells the Media Stream Handler that the default network of the UE is another one: what the connectivity service of Android does
    private fun defaultNetworkBecomes(networkId: Int) {
        val connectivity = RuntimeEnvironment.getApplication().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(connectivity).networkCallbacks.forEach { it.onAvailable(ShadowNetwork.newInstance(networkId)) }
    }

    // "- On detecting a change of access network during a media delivery session, if the accessReporting property in the Client Consumption Reporting
    // Configuration is set to true." and "A new consumption reporting unit shall be created when the media consumed changes or (if provisioned in the
    // consumption reporting configuration per clause 4.3.8) when the network used to access media at reference point M4d changes" (TS 26.510 clause
    // 5.3.6.1). The UE moves to another network while it consumes the media: the unit on the old network ends, a new unit for the same media starts,
    // and the report is sent at once with both; the first network that the platform reports is no change
    @Test
    fun case_0f1883a0b694_2a81662dde94_aChangeOfTheNetworkEndsTheUnitStartsANewOneAndSendsAReportAtOnceWhenAccessReportingIsEnabled() {
        startPlayback(accessReporting = true)
        representationSelected("v1")
        defaultNetworkBecomes(100)
        assertTrue("the first network is no change", reports().isEmpty())
        defaultNetworkBecomes(101)
        val units = units(reports().single())
        assertEquals(listOf("v1", "v1"), units.map { it.get("mediaConsumed").asText() })
        assertTrue(units[0].get("startTime").asText() <= units[1].get("startTime").asText())
        defaultNetworkBecomes(101)
        assertEquals("the same network again is no change", 1, reports().size)
    }

    // accessReporting is false or omitted: the access network change is not reported, and no unit starts for it
    @Test
    fun case_0f1883a0b694_2a81662dde94_aChangeOfTheNetworkSendsNothingAndStartsNoUnitWhenAccessReportingIsNotEnabled() {
        startPlayback(accessReporting = false)
        representationSelected("v1")
        defaultNetworkBecomes(100)
        defaultNetworkBecomes(101)
        assertTrue(reports().isEmpty())
        askForReport()
        assertEquals(listOf("v1"), units(reports().single()).map { it.get("mediaConsumed").asText() })
    }

    // TS 26.512 clause 12.2.1: "3) The ability to configure certain parameters on the Media Player using methods exposed at reference point M11d." The
    // Media Session Handler changes the consumption reporting configuration of the playback that is going on (UPDATE_PLAYBACK_CONSUMPTION_REPORTING_CONFIGURATION):
    // TS 26.510 clause 5.3.6.1: "The consumption reporting entity shall decide whether to activate the consumption reporting procedure for a particular media
    // delivery session at the start of that session and whenever the Client Consumption Reporting Configuration changes in the related Service Access
    // Information." The playback started with accessReporting false, where a change of network sends nothing; after the update the next change of network is
    // reported at once, and after an update that turns it off again it is not
    @Test
    fun case_708c50eb7d3c_theMediaSessionHandlerChangesTheConsumptionReportingConfigurationOfThePlaybackThatIsGoingOn() {
        startPlayback(accessReporting = false)
        representationSelected("v1")
        defaultNetworkBecomes(100)
        defaultNetworkBecomes(101)
        assertTrue("accessReporting is off: nothing is sent for the change of network", reports().isEmpty())
        updateConsumptionReportingConfiguration(ConsumptionRequest(accessReporting = true))
        defaultNetworkBecomes(102)
        assertEquals("accessReporting is on now: the change of network is reported at once", 1, reports().size)
        assertEquals(listOf("v1", "v1"), units(reports().single()).map { it.get("mediaConsumed").asText() })
        updateConsumptionReportingConfiguration(ConsumptionRequest(accessReporting = false))
        defaultNetworkBecomes(103)
        assertEquals("accessReporting is off again: nothing more is sent", 1, reports().size)
    }

    // the Media Session Handler sets the configuration of the playback by the method of reference point M11d
    private fun updateConsumptionReportingConfiguration(request: ConsumptionRequest) = harness.send(
        SessionHandlerMessageTypes.UPDATE_PLAYBACK_CONSUMPTION_REPORTING_CONFIGURATION,
        Bundle().apply { putParcelable("consumptionRequest", request) }
    )
}
