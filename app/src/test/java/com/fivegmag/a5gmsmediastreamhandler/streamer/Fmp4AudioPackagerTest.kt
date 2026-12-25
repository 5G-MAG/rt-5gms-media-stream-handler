package com.fivegmag.a5gmsmediastreamhandler.streamer

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The encapsulation of the encoded audio that the Media Capturing and Media Encoder(s) of a 5GMSu Client give, for the Media Upstream Client (ProjectTrackers
 * issues 20 and 170, cases d63fc1ce76c4 and cbc4b7c24aa0: "Content can then be uplink streamed by the Media Streamer in the 5GMSu Client to the 5GMSu AS
 * through reference point M4u"). The check is that the Media3 extractor reads the objects back as the audio track and the samples that were put in.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class Fmp4AudioPackagerTest {
    // AudioSpecificConfig of AAC-LC at 48 kHz with two channels
    private val config = byteArrayOf(0x11, 0x90.toByte())

    private fun sample(n: Int) = ByteArray(20 + n) { (n + it).toByte() }

    private fun packager(samplesPerSegment: Int = 3) = Fmp4AudioPackager(48000, 2, config, samplesPerSegment)

    @Test
    fun case_d63fc1ce76c4_theInitializationSegmentDescribesTheAudioTrack() {
        val init = packager().initializationSegment()
        assertEquals("init.mp4", init.name)
        assertEquals("audio/mp4", init.contentType)
        val parsed = Mp4Parse.parse(init)
        assertEquals(1, parsed.tracks)
        val format = parsed.format!!
        assertEquals(MimeTypes.AUDIO_AAC, format.sampleMimeType)
        assertEquals(48000, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertArrayEquals(config, format.initializationData[0])
    }

    @Test
    fun case_d63fc1ce76c4_aMediaSegmentIsGivenWhenItsSamplesAreComplete() {
        val packager = packager()
        assertNull(packager.add(sample(0)))
        assertNull(packager.add(sample(1)))
        val segment = packager.add(sample(2))
        assertNotNull(segment)
        assertEquals("seg-1.m4s", segment!!.name)
        assertEquals("audio/mp4", segment.contentType)
    }

    @Test
    fun case_d63fc1ce76c4_theSegmentsReadBackAsTheSamplesInOrderWithTheirTimes() {
        val packager = packager()
        val objects = arrayListOf(packager.initializationSegment())
        for (n in 0 until 7) packager.add(sample(n))?.let { objects.add(it) }
        packager.flush()?.let { objects.add(it) }
        assertEquals(listOf("init.mp4", "seg-1.m4s", "seg-2.m4s", "seg-3.m4s"), objects.map { it.name })
        val parsed = Mp4Parse.parse(*objects.toTypedArray())
        assertEquals(7, parsed.samples.size)
        for (n in 0 until 7) {
            assertArrayEquals(sample(n), parsed.samples[n].data)
            // an AAC frame is 1024 samples long: the time of a sample is its number times 1024 / 48000 s
            assertTrue("sample $n at ${parsed.samples[n].timeUs}", Math.abs(parsed.samples[n].timeUs - n * 1024L * 1_000_000L / 48000L) <= 1)
        }
    }

    @Test
    fun case_d63fc1ce76c4_aSegmentThatIsNotCompleteIsGivenByFlushOnlyOnceAndNotWhenEmpty() {
        val packager = packager()
        assertNull(packager.flush())
        packager.add(sample(0))
        assertEquals("seg-1.m4s", packager.flush()!!.name)
        assertNull(packager.flush())
    }
}
