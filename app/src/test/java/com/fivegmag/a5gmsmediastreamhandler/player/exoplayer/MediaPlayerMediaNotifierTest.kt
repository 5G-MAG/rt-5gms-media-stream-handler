package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents as Events
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The notifications of the Media Player about the media and the buffer (TS 26.512 V19.3.0 table 13.2.5-1: SOURCE_INITIALIZED, AVAILABLE_MEDIA_CHANGED,
 * BUFFER_EMPTY, BUFFER_LOADED, AST_IN_FUTURE) and the status information about the media (table 13.2.6-1: mediaSetting, availableMediaOptions,
 * availableServiceDescriptions)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaPlayerMediaNotifierTest {
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val notifications = ArrayList<MediaPlayerNotification>()
    private var now = 1_000_000L
    private val notifier = MediaPlayerMediaNotifier(player, { "sid-1" }, { now }) { notifications.add(it) }

    private fun group(id: String, mimeType: String, selected: Boolean = true, supported: Boolean = true, language: String? = null): Tracks.Group {
        val format = Format.Builder().setId("r-$id").setSampleMimeType(mimeType).setCodecs("codec").setLanguage(language).setAverageBitrate(500_000).build()
        return Tracks.Group(TrackGroup(id, format), false, intArrayOf(if (supported) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE), booleanArrayOf(selected))
    }

    private fun tracks(vararg groups: Tracks.Group) = Tracks(groups.toList())
    private fun events() = notifications.map { it.event }
    private fun media() = notifications.map { it.event to it.mediaType }

    // "Triggered when the source is set up and ready."
    @Test
    fun case_fbf33b7a4eb4_theSourceIsInitializedWhenItsTracksAreKnownAndAgainForTheNextMedia() {
        notifier.onTracksChanged(Tracks.EMPTY)
        assertTrue(notifications.isEmpty())
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264)))
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC)))
        assertEquals(1, events().count { it == Events.SOURCE_INITIALIZED })
        notifier.mediaReset()
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264)))
        assertEquals(2, events().count { it == Events.SOURCE_INITIALIZED })
        assertTrue(notifications.all { it.mediaDeliverySessionId == "sid-1" })
    }

    // "The list of available media has changed." with the media type: video, audio, subtitle, all
    @Test
    fun case_fbf33b7a4eb4_aChangeOfTheAvailableMediaIsNotifiedForItsMediaType() {
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264)))
        assertEquals(listOf(Events.SOURCE_INITIALIZED to null, Events.AVAILABLE_MEDIA_CHANGED to "video"), media())
        notifications.clear()
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC)))
        assertEquals(listOf(Events.AVAILABLE_MEDIA_CHANGED to "audio"), media())
        notifications.clear()
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC, selected = false)))
        assertTrue(notifications.isEmpty())
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), group("3", MimeTypes.TEXT_VTT)))
        assertEquals(listOf(Events.AVAILABLE_MEDIA_CHANGED to "subtitle"), media())
    }

    @Test
    fun case_fbf33b7a4eb4_aChangeOfSeveralMediaTypesIsAChangeOfAll() {
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC)))
        assertEquals(listOf(Events.SOURCE_INITIALIZED to null, Events.AVAILABLE_MEDIA_CHANGED to MediaPlayerMediaTypes.ALL), media())
    }

    // The media that the player cannot play are not available
    @Test
    fun case_fbf33b7a4eb4_aGroupThatThePlayerCannotPlayIsNotAvailable() {
        notifier.onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264), group("9", MimeTypes.VIDEO_H265, supported = false)))
        assertEquals(mapOf("video" to listOf("1")), MediaTypes.available(tracks(group("1", MimeTypes.VIDEO_H264), group("9", MimeTypes.VIDEO_H265, supported = false))))
    }

    // "Triggered when the media playback platform's buffer state changes to stalled." and "... to loaded.", for each media type that is played
    @Test
    fun case_fbf33b7a4eb4_theBufferStateIsNotifiedForEachMediaTypeThatIsPlayed() {
        every { player.currentTracks } returns tracks(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), group("3", MimeTypes.TEXT_VTT, selected = false))
        notifier.onPlaybackStateChanged(Player.STATE_BUFFERING)
        notifier.onPlaybackStateChanged(Player.STATE_BUFFERING)
        assertEquals(listOf(Events.BUFFER_EMPTY to "video", Events.BUFFER_EMPTY to "audio"), media())
        notifications.clear()
        notifier.onPlaybackStateChanged(Player.STATE_READY)
        notifier.onPlaybackStateChanged(Player.STATE_READY)
        assertEquals(listOf(Events.BUFFER_LOADED to "video", Events.BUFFER_LOADED to "audio"), media())
    }

    @Test
    fun case_fbf33b7a4eb4_aBufferThatWasNeverEmptyIsNotLoaded() {
        every { player.currentTracks } returns tracks(group("1", MimeTypes.VIDEO_H264))
        notifier.onPlaybackStateChanged(Player.STATE_READY)
        notifier.onPlaybackStateChanged(Player.STATE_BUFFERING)
        notifier.onPlaybackStateChanged(Player.STATE_ENDED)
        notifier.onPlaybackStateChanged(Player.STATE_READY)
        assertEquals(listOf(Events.BUFFER_EMPTY), events())
    }

    // "Sent when the media playback platform reports stalled.": the player waits for data for three seconds, after it was ready to play
    private fun stallNotifier(): MediaPlayerMediaNotifier =
        MediaPlayerMediaNotifier(player, { "sid-1" }, { now }, android.os.Handler(android.os.Looper.getMainLooper()), 3000L) { notifications.add(it) }

    private fun idle(ms: Long) = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)

    @Test
    fun case_fbf33b7a4eb4_aWaitForDataThatLastsThreeSecondsIsAStallNotifiedOncePerStall() {
        val stall = stallNotifier()
        every { player.currentTracks } returns tracks(group("1", MimeTypes.VIDEO_H264))
        stall.onPlaybackStateChanged(Player.STATE_READY)
        every { player.playbackState } returns Player.STATE_BUFFERING
        stall.onPlaybackStateChanged(Player.STATE_BUFFERING)
        idle(2900)
        assertEquals(listOf(Events.BUFFER_EMPTY), events())
        idle(200)
        idle(5000)
        assertEquals(listOf(Events.BUFFER_EMPTY, Events.PLAYBACK_STALLED), events())
        assertEquals("sid-1", notifications.last().mediaDeliverySessionId)
        every { player.playbackState } returns Player.STATE_READY
        stall.onPlaybackStateChanged(Player.STATE_READY)
        every { player.playbackState } returns Player.STATE_BUFFERING
        stall.onPlaybackStateChanged(Player.STATE_BUFFERING)
        idle(3100)
        assertEquals(2, events().count { it == Events.PLAYBACK_STALLED })
    }

    @Test
    fun case_fbf33b7a4eb4_aWaitThatEndsBeforeThreeSecondsOrComesBeforePlaybackWasReadyIsNoStall() {
        val stall = stallNotifier()
        every { player.currentTracks } returns tracks(group("1", MimeTypes.VIDEO_H264))
        every { player.playbackState } returns Player.STATE_BUFFERING
        stall.onPlaybackStateChanged(Player.STATE_BUFFERING)
        idle(10_000)
        stall.onPlaybackStateChanged(Player.STATE_READY)
        stall.onPlaybackStateChanged(Player.STATE_BUFFERING)
        idle(2000)
        every { player.playbackState } returns Player.STATE_READY
        stall.onPlaybackStateChanged(Player.STATE_READY)
        idle(10_000)
        assertTrue(events().none { it == Events.PLAYBACK_STALLED })
    }

    private fun manifest(type: String, availabilityStartTime: String) = DashManifestParser().parse(
        android.net.Uri.parse("http://example.com/live.mpd"),
        """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="$type" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" availabilityStartTime="$availabilityStartTime" mediaPresentationDuration="PT3S">
  <Period id="p1" start="PT0S">
    <AdaptationSet id="1" contentType="video" mimeType="video/mp4">
      <SegmentTemplate timescale="1" duration="1" startNumber="1" initialization="i.mp4" media="s${'$'}Number${'$'}.m4s"/>
      <Representation id="v1" bandwidth="500000" width="640" height="360" codecs="avc1.4d401e"/>
    </AdaptationSet>
  </Period>
</MPD>""".byteInputStream()
    )

    // "Triggered when playback will not start yet as the MPD's availabilityStartTime is in the future." with the time before playback will start
    @Test
    fun case_fbf33b7a4eb4_anAvailabilityStartTimeInTheFutureIsNotifiedOnceWithTheTimeBeforePlaybackStarts() {
        now = java.time.Instant.parse("2030-01-01T00:00:00Z").toEpochMilli()
        every { player.currentManifest } returns manifest("dynamic", "2030-01-01T00:00:30Z")
        notifier.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        notifier.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        assertEquals(listOf(Events.AST_IN_FUTURE), events())
        assertEquals(30_000L, notifications.single().timeBeforePlaybackMs)
    }

    @Test
    fun case_fbf33b7a4eb4_anAvailabilityStartTimeThatHasPassedOrAStaticPresentationIsNotNotified() {
        now = java.time.Instant.parse("2030-01-01T00:01:00Z").toEpochMilli()
        every { player.currentManifest } returns manifest("dynamic", "2030-01-01T00:00:30Z")
        notifier.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        every { player.currentManifest } returns manifest("static", "2031-01-01T00:00:30Z")
        notifier.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        every { player.currentManifest } returns null
        notifier.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        assertTrue(notifications.isEmpty())
    }

    // Table 13.2.6-1: mediaSetting for each media type, from the Adaptation Set that is selected and the Format of its track
    @Test
    fun case_458dd4e5cc8e_theMediaSettingIsThatOfTheSelectedAdaptationSetOfEachMediaType() {
        every { player.currentTracks } returns tracks(
            group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC, language = "en"), group("5", MimeTypes.AUDIO_AAC, selected = false, language = "fr")
        )
        val adapter = adapterWith(player)
        val all = adapter.getStatusInformation(StatusInformation.MEDIA_SETTING, MediaPlayerMediaTypes.ALL) as List<*>
        assertEquals(listOf("video" to "1", "audio" to "2"), all.map { (it as MediaSetting).mediaType to it.adaptationSetId })
        val audio = (adapter.getStatusInformation(StatusInformation.MEDIA_SETTING, "audio") as List<*>).single() as MediaSetting
        assertEquals("r-2", audio.representationId)
        assertEquals("en", audio.language)
        assertEquals("codec", audio.codecs)
        assertEquals(500_000, audio.bitrate)
        assertTrue((adapter.getStatusInformation(StatusInformation.MEDIA_SETTING, "subtitle") as List<*>).isEmpty())
    }

    // Table 13.2.6-1: availableMediaOptions, the Adaptation Sets that the application can select, by media type or all
    @Test
    fun case_458dd4e5cc8e_theAvailableMediaOptionsAreTheAdaptationSetsOfAMediaTypeOrAll() {
        every { player.currentTracks } returns tracks(
            group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), group("5", MimeTypes.AUDIO_AAC, selected = false), group("7", MimeTypes.TEXT_VTT, supported = false)
        )
        val adapter = adapterWith(player)
        assertEquals(listOf("2", "5"), adapter.getStatusInformation(StatusInformation.AVAILABLE_MEDIA_OPTIONS, "audio"))
        assertEquals(listOf("1", "2", "5"), adapter.getStatusInformation(StatusInformation.AVAILABLE_MEDIA_OPTIONS, "all"))
        assertEquals(listOf("1", "2", "5"), adapter.getStatusInformation(StatusInformation.AVAILABLE_MEDIA_OPTIONS))
        assertEquals(emptyList<String>(), adapter.getStatusInformation(StatusInformation.AVAILABLE_MEDIA_OPTIONS, "subtitle"))
    }

    // Table 13.2.6-1: availableServiceDescriptions, "either configured ones or the ones in the MPD", each with the id to select it with
    @Test
    fun case_458dd4e5cc8e_theAvailableServiceDescriptionsAreThoseOfTheManifestAndThoseConfigured() {
        val adapter = adapterWith(player)
        val declared = ServiceDescriptionParser.parse(
            """<MPD type="dynamic"><ServiceDescription id="1"><Scope/><Latency target="3000"/></ServiceDescription><ServiceDescription id="2"><Latency target="6000"/></ServiceDescription></MPD>""".toByteArray()
        )
        adapter.javaClass.getDeclaredField("serviceOperationPoints").also { it.isAccessible = true }.get(adapter).let { (it as ServiceOperationPoints).manifestLoaded(declared) }
        adapter.setServiceDescriptions(listOf(ServiceDescriptionSettings(2L), ServiceDescriptionSettings(9L)))
        val available = adapter.getStatusInformation(StatusInformation.AVAILABLE_SERVICE_DESCRIPTIONS) as List<*>
        assertEquals(listOf(1L, 2L, 9L), available.map { (it as AvailableServiceDescription).id })
        assertEquals(declared[0].point, (available[0] as AvailableServiceDescription).serviceOperationPoint)
        assertEquals(null, (available[2] as AvailableServiceDescription).serviceOperationPoint)
    }

    // "sent when the DASH client has selected a service description" and "Sent when the DASH client has changed a service description"
    @Test
    fun case_fbf33b7a4eb4_aServiceDescriptionThatBecomesOperativeIsSelectedAndAnotherOneIsChanged() {
        val seen = ArrayList<String>()
        val points = ServiceOperationPoints(onServiceDescription = { seen.add(it) }) {}
        val declared = ServiceDescriptionParser.parse(
            """<MPD type="dynamic"><ServiceDescription id="1"><Latency target="3000"/></ServiceDescription><ServiceDescription id="2"><Scope/><Latency target="6000"/></ServiceDescription></MPD>""".toByteArray()
        )
        points.manifestLoaded(declared)
        assertEquals(listOf(Events.SERVICE_DESCRIPTION_SELECTED), seen)
        points.manifestLoaded(declared)
        assertEquals(listOf(Events.SERVICE_DESCRIPTION_SELECTED), seen)
        points.serviceDescriptionSelected(2L)
        assertEquals(listOf(Events.SERVICE_DESCRIPTION_SELECTED, Events.SERVICE_DESCRIPTION_CHANGED), seen)
        points.clear()
        points.manifestLoaded(declared)
        assertEquals(listOf(Events.SERVICE_DESCRIPTION_SELECTED, Events.SERVICE_DESCRIPTION_CHANGED, Events.SERVICE_DESCRIPTION_SELECTED), seen)
    }

    // The adapter that is initialized has the notifier registered: what it notifies reaches the listeners of the application
    @Test
    fun case_fbf33b7a4eb4_theInitializedAdapterGivesTheNotificationsOfTheMediaToItsListeners() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val adapter = ExoPlayerAdapter()
        adapter.initialize(mockk<androidx.media3.ui.PlayerView>(relaxed = true), context)
        try {
            val received = ArrayList<MediaPlayerNotification>()
            adapter.addNotificationListener { received.add(it) }
            adapter.javaClass.getDeclaredField("mediaNotifier").also { it.isAccessible = true }.get(adapter).let {
                (it as MediaPlayerMediaNotifier).onTracksChanged(tracks(group("1", MimeTypes.VIDEO_H264)))
            }
            assertEquals(listOf(Events.SOURCE_INITIALIZED, Events.AVAILABLE_MEDIA_CHANGED), received.map { it.event })
        } finally {
            adapter.destroy()
        }
    }

    private fun adapterWith(player: ExoPlayer): ExoPlayerAdapter {
        val adapter = ExoPlayerAdapter()
        adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.set(adapter, player)
        return adapter
    }
}
