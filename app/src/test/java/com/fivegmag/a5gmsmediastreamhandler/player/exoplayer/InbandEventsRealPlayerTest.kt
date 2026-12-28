package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.text.CueGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The Segments of a presentation as the Media Stream Handler receives them from the 5GMSd AS, with the real Media3 player and a MockWebServer: the
 * Segments are ISO BMFF (the CMAF encapsulation) with the subtitles of the presentation in TTML, which a player without a video decoder plays, and a
 * Segment carries an in-band event (an emsg box) of the service description scheme (clause K.6 of ISO/IEC 23009-1). The player parses the Segments, and the event that it extracts
 * activates the service description that it names.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class InbandEventsRealPlayerTest {
    private val scheme = ServiceDescriptionActivation.SCHEME
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    // the Adaptation Set of the subtitles declares the in-band event stream of the scheme
    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT6S">
  <Period id="p1">
    <AdaptationSet id="2" contentType="text" mimeType="application/mp4" codecs="stpp.ttml.im1t" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <InbandEventStream schemeIdUri="$scheme"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="subs/init.mp4" media="subs/s${'$'}Number${'$'}.m4s"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    @After
    fun tearDown() {
        harness.stop()
        server.shutdown()
    }

    private fun exoPlayer(): ExoPlayer {
        val adapter = harness.adapter.getExoPlayerAdapter()
        return adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(adapter) as ExoPlayer
    }

    private fun activeDescriptions(): Set<Long> {
        val adapter = harness.adapter.getExoPlayerAdapter()
        val activation = adapter.javaClass.getDeclaredField("serviceDescriptionActivation").also { it.isAccessible = true }.get(adapter) as ServiceDescriptionActivation
        return activation.activeIds()
    }

    private fun serve(eventMessage: String?) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                val path = request.path!!
                return when {
                    path.startsWith("/manifest.mpd") -> MockResponse().setBody(manifest).setHeader("Content-Type", "application/dash+xml")
                    path.startsWith("/subs/init.mp4") -> MockResponse().setBody(Buffer().write(initSegment())).setHeader("Content-Type", "video/mp4")
                    path.startsWith("/subs/s") -> {
                        val number = path.substringAfter("/subs/s").substringBefore(".m4s").toInt()
                        MockResponse().setBody(Buffer().write(mediaSegment(number, if (number == 2) eventMessage else null))).setHeader("Content-Type", "video/mp4")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    private fun triggerPlayback(eventMessage: String?) {
        serve(eventMessage)
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1",
            mediaDeliverySessionIdentifier = "mds-1"
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
    }

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            // the clock of the test moves on with the real time, so that the player has a position
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            if (found()) return
            Thread.sleep(50)
        }
        val tracks = exoPlayer().currentTracks.groups.map { g -> g.type.toString() + ":" + (0 until g.length).map { g.getTrackFormat(it).id + "/" + g.getTrackFormat(it).sampleMimeType + "/" + g.isTrackSelected(it) } }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}, the tracks ${tracks}, the error ${exoPlayer().playerError}")
    }

    // the application shows the subtitles: the text track is selected as soon as the manifest has made it known, and its Segments are requested
    private fun showSubtitles() {
        val player = exoPlayer()
        waitFor("know a text track from the manifest") { player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        val group = player.currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
    }

    // TS 26.512 clause 10.2: "2) The Segment formats that are passed through the DASH Access Client and processed in the Media Playback and Content
    // Decryption Platform. Note that the DASH Access Client may parse Segments to extract, for example, In-band Events or producer reference times." The
    // Segments of the Representation are ISO BMFF: the player requests the initialization Segment and the media Segments from the 5GMSd AS, the platform
    // processes them (the cue of the subtitles is presented), and the in-band event that the Access Client extracts from the second Segment (at 2.5 seconds)
    // reaches the Media Stream Handler and activates the service description that the event names
    @Test
    fun case_aaff540961d6_theSegmentsArePassedThroughTheDashClientAndAnInbandEventOfASegmentActivatesTheServiceDescriptionItNames() {
        triggerPlayback(eventMessage = "7")
        val cues = CopyOnWriteArrayList<String>()
        waitFor("know a text track from the manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        exoPlayer().addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                cueGroup.cues.forEach { cue -> cue.text?.let { cues.add(it.toString()) } }
            }
        })
        showSubtitles()
        waitFor("request the media Segments") { requests.any { it.path!!.startsWith("/subs/s2.m4s") } }
        assertTrue("the initialization Segment is requested", requests.any { it.path!!.startsWith("/subs/init.mp4") })
        waitFor("present the cue of the Segment") { cues.isNotEmpty() }
        assertEquals("Segment 1", cues.first())
        waitFor("activate the service description of the in-band event") { activeDescriptions().isNotEmpty() }
        assertEquals(setOf(7L), activeDescriptions())
    }

    // ---- the Segments: ISO BMFF with TTML (stpp) samples, CMAF-like, built here as the 5GMSd AS would serve them

    private fun int(v: Int): ByteArray = ByteBuffer.allocate(4).putInt(v).array()
    private fun long(v: Long): ByteArray = ByteBuffer.allocate(8).putLong(v).array()
    private fun short(v: Int): ByteArray = ByteBuffer.allocate(2).putShort(v.toShort()).array()
    private fun cstr(s: String): ByteArray = s.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
    private fun box(type: String, vararg payload: ByteArray): ByteArray {
        val body = payload.fold(ByteArray(0)) { all, part -> all + part }
        return int(8 + body.size) + type.toByteArray(Charsets.US_ASCII) + body
    }

    private fun matrix(): ByteArray = int(0x00010000) + int(0) + int(0) + int(0) + int(0x00010000) + int(0) + int(0) + int(0) + int(0x40000000)

    private fun initSegment(): ByteArray {
        val mvhd = box("mvhd", int(0), int(0), int(0), int(1000), int(0), int(0x00010000), short(0x0100), short(0), ByteArray(8), matrix(), ByteArray(24), int(2))
        val tkhd = box("tkhd", int(3), int(0), int(0), int(1), int(0), int(0), ByteArray(8), short(0), short(0), short(0), short(0), matrix(), int(0), int(0))
        val mdhd = box("mdhd", int(0), int(0), int(0), int(1000), int(0), short(0x55c4), short(0))
        val hdlr = box("hdlr", int(0), int(0), "subt".toByteArray(Charsets.US_ASCII), ByteArray(12), cstr(""))
        val stsd = box("stsd", int(0), int(1), box("stpp", ByteArray(6), short(1), cstr("http://www.w3.org/ns/ttml"), cstr(""), cstr("")))
        val stbl = box("stbl", stsd, box("stts", int(0), int(0)), box("stsc", int(0), int(0)), box("stsz", int(0), int(0), int(0)), box("stco", int(0), int(0)))
        val dinf = box("dinf", box("dref", int(0), int(1), box("url ", int(1))))
        val minf = box("minf", box("sthd", int(0)), dinf, stbl)
        val trak = box("trak", tkhd, box("mdia", mdhd, hdlr, minf))
        val mvex = box("mvex", box("trex", int(0), int(1), int(1), int(0), int(0), int(0)))
        return box("ftyp", "iso6".toByteArray(Charsets.US_ASCII), int(0), "iso6".toByteArray(Charsets.US_ASCII), "cmfc".toByteArray(Charsets.US_ASCII)) + box("moov", mvhd, trak, mvex)
    }

    // the media Segment of two seconds with its TTML cue, and in front of the movie fragment the emsg box (version 1) of the event, if it has one
    private fun mediaSegment(number: Int, eventMessage: String?): ByteArray {
        val startMs = (number - 1) * 2000L
        val ttml = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">Segment $number</p></div></body></tt>""".toByteArray()
        fun moof(dataOffset: Int): ByteArray {
            val tfhd = box("tfhd", int(0x020000), int(1))
            val tfdt = box("tfdt", int(0x01000000), long(startMs))
            val trun = box("trun", int(0x000301), int(1), int(dataOffset), int(2000), int(ttml.size))
            return box("moof", box("mfhd", int(0), int(number)), box("traf", tfhd, tfdt, trun))
        }
        val size = moof(0).size
        val emsg = eventMessage?.let { box("emsg", int(0x01000000), int(1000), long(startMs + 500), int(60000), int(5), cstr(scheme), cstr(""), it.toByteArray()) } ?: ByteArray(0)
        return emsg + moof(size + 8) + box("mdat", ttml)
    }
}
