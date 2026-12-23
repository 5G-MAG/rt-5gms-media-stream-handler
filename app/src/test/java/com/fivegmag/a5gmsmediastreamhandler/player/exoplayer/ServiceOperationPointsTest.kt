package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Service Operation Points of the presentation manifest in the status information of the Media Player (TS 26.512 V19.3.0 clause 13.2.6, tables
 * 13.2.6-1 and 13.2.6-2) and the notification OPERATION_POINT_CHANGED (table 13.2.5-1)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ServiceOperationPointsTest {
    private fun mpd(type: String = "dynamic", descriptions: String) = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="$type" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" availabilityStartTime="2024-01-01T00:00:00Z" mediaPresentationDuration="PT3S">
  $descriptions
  <Period id="p1" start="PT0S">
    <AdaptationSet id="1" contentType="video" mimeType="video/mp4">
      <SegmentTemplate timescale="1" duration="1" startNumber="1" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/seg${'$'}Number${'$'}.m4s"/>
      <Representation id="v1" bandwidth="500000" width="640" height="360" codecs="avc1.4d401e"/>
    </AdaptationSet>
  </Period>
</MPD>""".toByteArray()

    private val descriptions = """
  <ServiceDescription id="1">
    <Scope schemeIdUri="urn:mpeg:dash:servicedescription:event"/>
    <Latency target="3000" min="2000" max="5000"/>
    <PlaybackRate min="0.96" max="1.04"/>
  </ServiceDescription>
  <ServiceDescription id="2">
    <Latency target="6000" max="9000"/>
    <OperatingBandwidth mediaType="video" min="500000" max="4000000" target="2500000"/>
    <OperatingBandwidth mediaType="audio" max="128000"/>
    <OperatingBandwidth min="1000000" max="5000000"/>
  </ServiceDescription>
  <ServiceDescription>
    <Latency target="1000"/>
  </ServiceDescription>"""

    // Table 13.2.6-2: the parameters of a Service Operation Point, read from the ServiceDescription of the manifest
    @Test
    fun case_9188a682b348_theServiceDescriptionsOfTheManifestAreServiceOperationPoints() {
        val declared = ServiceDescriptionParser.parse(mpd(descriptions = descriptions))
        assertEquals(listOf(1L, 2L), declared.map { it.id })
        assertEquals(listOf(true, false), declared.map { it.hasScope })
        val first = declared[0].point
        assertEquals("1", first.externalIdentifier)
        assertEquals("live", first.mode)
        assertEquals(LatencyParameters(3000, 5000, 2000), first.latency)
        assertEquals(PlaybackRateParameters(1.04, 0.96), first.playbackRate)
        assertTrue(first.bitRates.isEmpty())
        val second = declared[1].point
        assertEquals("2", second.externalIdentifier)
        assertEquals(LatencyParameters(6000, 9000, null), second.latency)
        assertNull(second.playbackRate)
        assertEquals(
            mapOf(
                "video" to BitRateParameters(2_500_000L, 4_000_000L, 500_000L),
                "audio" to BitRateParameters(null, 128_000L, null),
                "all" to BitRateParameters(null, 5_000_000L, 1_000_000L)
            ),
            second.bitRates
        )
        // what the manifest does not declare is not made up
        assertNull(second.maxBufferTimeMs)
        assertNull(second.switchBufferTimeMs)
        assertTrue(second.playerSpecificParameters.isEmpty())
    }

    // Table 13.2.6-2: vod operates without latency requirements, live maintains configured target latencies
    @Test
    fun case_9188a682b348_aPresentationThatIsNotDynamicOperatesInTheModeVod() {
        val declared = ServiceDescriptionParser.parse(mpd("static", descriptions))
        assertEquals(listOf("vod", "vod"), declared.map { it.point.mode })
    }

    @Test
    fun case_9188a682b348_aDynamicPresentationWithoutALatencyOperatesInTheModeVod() {
        val declared = ServiceDescriptionParser.parse(mpd(descriptions = """<ServiceDescription id="7"><PlaybackRate min="0.9" max="1.1"/></ServiceDescription>"""))
        assertEquals("vod", declared.single().point.mode)
    }

    @Test
    fun case_9188a682b348_aManifestWithoutServiceDescriptionsDeclaresNoPoint() {
        assertTrue(ServiceDescriptionParser.parse(mpd(descriptions = "")).isEmpty())
    }

    // The manifest parser of the player gives the manifest as Media3 does, and the descriptions of the same bytes
    @Test
    fun case_9188a682b348_theManifestParserOfThePlayerGivesTheServiceDescriptionsAndTheManifest() {
        val seen = ArrayList<List<DeclaredServiceDescription>>()
        val manifest = ServiceDescriptionManifestParser { seen.add(it) }.parse(android.net.Uri.parse("http://example.com/live.mpd"), mpd(descriptions = descriptions).inputStream())
        assertEquals(1, manifest.periodCount)
        assertEquals(listOf(1L, 2L), seen.single().map { it.id })
    }

    private val changes = ArrayList<String?>()
    private val points = ServiceOperationPoints { changes.add(it) }
    private val declared = ServiceDescriptionParser.parse(mpd(descriptions = descriptions))

    // Table 13.2.6-1: operativeServiceOperationPoint is a zero-based index into serviceOperationPoints, -1 if the array is empty
    @Test
    fun case_9188a682b348_withoutPointsNoneIsOperative() {
        assertEquals(-1, points.operative())
        assertTrue(points.points().isEmpty())
        points.manifestLoaded(emptyList())
        assertEquals(-1, points.operative())
        assertTrue(changes.isEmpty())
    }

    // The player applies the descriptions without a Scope: the first one is operative; the first determination is announced
    @Test
    fun case_eea760fc1335_theFirstPointWithoutAScopeIsOperativeAndItsDeterminationIsAnnounced() {
        points.manifestLoaded(declared)
        assertEquals(listOf("1", "2").size, points.points().size)
        assertEquals(1, points.operative())
        assertEquals(listOf<String?>("2"), changes)
    }

    // "Any change to a parameter below shall be announced with a notification OPERATION_POINT_CHANGED"
    @Test
    fun case_eea760fc1335_aChangeOfAParameterOfAPointIsAnnouncedAndTheSameManifestIsNot() {
        points.manifestLoaded(declared)
        changes.clear()
        points.manifestLoaded(declared)
        assertTrue(changes.isEmpty())
        val changed = ServiceDescriptionParser.parse(mpd(descriptions = descriptions.replace("""target="6000"""", """target="7000"""")))
        points.manifestLoaded(changed)
        assertEquals(listOf<String?>("2"), changes)
        assertEquals(LatencyParameters(7000, 9000, null), points.points()[1].latency)
    }

    // The application selects a service description (clause 13.2.4, serviceDescriptionId): its point is operative; an id that no description has changes nothing
    @Test
    fun case_eea760fc1335_theSelectionOfTheApplicationMakesAnotherPointOperative() {
        points.manifestLoaded(declared)
        changes.clear()
        points.serviceDescriptionSelected(1L)
        assertEquals(0, points.operative())
        assertEquals(listOf<String?>("1"), changes)
        points.serviceDescriptionSelected(99L)
        assertEquals(1, points.operative())
        assertEquals(listOf<String?>("1", "2"), changes)
        points.serviceDescriptionSelected(null)
        assertEquals(listOf<String?>("1", "2"), changes)
    }

    @Test
    fun case_eea760fc1335_whenThePointsGoTheNewPresentationAnnouncesItsOwn() {
        points.manifestLoaded(declared)
        changes.clear()
        points.clear()
        assertEquals(-1, points.operative())
        assertTrue(points.points().isEmpty())
        points.manifestLoaded(declared)
        assertEquals(listOf<String?>("2"), changes)
    }

    @Test
    fun case_eea760fc1335_aManifestThatNoLongerHasAPointAnnouncesThatNoneIsSelected() {
        points.manifestLoaded(declared)
        changes.clear()
        points.manifestLoaded(emptyList())
        assertEquals(listOf<String?>(null), changes)
        assertEquals(-1, points.operative())
    }

    // The adapter has the points in its status information and notifies the change with the reference of the selected point
    @Test
    fun case_eea760fc1335_9188a682b348_theAdapterNotifiesTheChangeAndGivesTheStatusInformation() {
        val player = mockk<androidx.media3.exoplayer.ExoPlayer>(relaxed = true)
        val adapter = ExoPlayerAdapter()
        fun set(name: String, value: Any?) = adapter.javaClass.getDeclaredField(name).also { it.isAccessible = true }.set(adapter, value)
        val notifications = ArrayList<MediaPlayerNotification>()
        set("playerInstance", player)
        set("notifier", MediaPlayerNotifier(player, { "sid" }) { notifications.add(it) })
        val tracker = adapter.javaClass.getDeclaredField("serviceOperationPoints").also { it.isAccessible = true }.get(adapter) as ServiceOperationPoints
        tracker.manifestLoaded(declared)
        adapter.setServiceDescriptionId(1L)
        assertEquals(
            listOf(
                MediaPlayerNotification(MediaPlayerNotificationEvents.OPERATION_POINT_CHANGED, "sid", null, null, "2"),
                MediaPlayerNotification(MediaPlayerNotificationEvents.SERVICE_DESCRIPTION_SELECTED, "sid"),
                MediaPlayerNotification(MediaPlayerNotificationEvents.OPERATION_POINT_CHANGED, "sid", null, null, "1"),
                MediaPlayerNotification(MediaPlayerNotificationEvents.SERVICE_DESCRIPTION_CHANGED, "sid")
            ),
            notifications
        )
        assertEquals(declared.map { it.point }, adapter.getStatusInformation(StatusInformation.SERVICE_OPERATION_POINTS))
        assertEquals(0, adapter.getStatusInformation(StatusInformation.OPERATIVE_SERVICE_OPERATION_POINT))
    }
}
