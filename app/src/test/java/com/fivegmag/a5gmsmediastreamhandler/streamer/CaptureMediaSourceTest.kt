package com.fivegmag.a5gmsmediastreamhandler.streamer

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The capture device as the tests have it: the test gives the frames that a microphone would, when it wants to */
class FakeCaptureDevice(override val sampleRate: Int = 48000, override val channelCount: Int = 2) : CaptureDevice {
    var started = 0
    var stopped = 0
    private var sink: ((RawAudio) -> Unit)? = null
    private var onEnd: (() -> Unit)? = null

    override fun start(sink: (RawAudio) -> Unit, onEnd: () -> Unit) {
        started += 1
        this.sink = sink
        this.onEnd = onEnd
    }

    override fun stop() {
        stopped += 1
    }

    fun deliver(pcm: ByteArray, timeUs: Long = 0) = sink!!(RawAudio(pcm, timeUs))
    fun end() = onEnd!!()
}

/** An encoder that gives each raw audio it gets as one access unit, so that the tests can follow the bytes through the pipeline */
class FakeAudioEncoder(private val config: ByteArray = byteArrayOf(0x11, 0x90.toByte())) : AudioEncoder {
    var started = 0
    var stopped = 0
    var ended = 0
    private var listener: AudioEncoder.Listener? = null

    override fun start(listener: AudioEncoder.Listener) {
        started += 1
        this.listener = listener
        listener.onConfiguration(config)
    }

    override fun encode(audio: RawAudio) = listener!!.onSample(audio.pcm)

    override fun end() {
        ended += 1
        listener!!.onEnd()
    }

    override fun stop() {
        stopped += 1
    }
}

/**
 * The Media Capturing and the Media Encoder(s) of the 5GMSu Client as a media source of the Media Streamer (ProjectTrackers issues 20 and 170, cases
 * d63fc1ce76c4 and cbc4b7c24aa0): a capture device that transforms the signal into digital media data, an encoder that compresses it and the encapsulation of
 * the Media Upstream Client, with the device and the encoder as the test doubles above.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CaptureMediaSourceTest {
    private val device = FakeCaptureDevice()
    private val encoder = FakeAudioEncoder()
    private val given = ArrayList<MediaObject>()

    private fun unit(n: Int) = ByteArray(30 + n) { (n * 3 + it).toByte() }

    // 64 ms at 48 kHz are three access units of 1024 samples
    private fun source() = CaptureMediaSource(device, encoder, 64)

    @Test
    fun case_d63fc1ce76c4_startingTheSourceStartsTheEncoderAndTheDeviceAndGivesTheInitializationSegmentFirst() {
        source().start { given.add(it) }
        assertEquals(1, encoder.started)
        assertEquals(1, device.started)
        assertEquals(listOf("init.mp4"), given.map { it.name })
        assertEquals(1, Mp4Parse.parse(given[0]).tracks)
    }

    @Test
    fun case_d63fc1ce76c4_theCapturedAudioIsGivenAsSegmentsThatReadBackAsTheEncodedSamples() {
        source().start { given.add(it) }
        for (n in 0 until 6) device.deliver(unit(n))
        assertEquals(listOf("init.mp4", "seg-1.m4s", "seg-2.m4s"), given.map { it.name })
        assertEquals(listOf("audio/mp4", "audio/mp4", "audio/mp4"), given.map { it.contentType })
        val parsed = Mp4Parse.parse(*given.toTypedArray())
        assertEquals(6, parsed.samples.size)
        for (n in 0 until 6) assertArrayEquals(unit(n), parsed.samples[n].data)
    }

    @Test
    fun case_cbc4b7c24aa0_theEndOfTheDeviceEndsTheEncoderAndGivesTheLastSegment() {
        source().start { given.add(it) }
        for (n in 0 until 4) device.deliver(unit(n))
        device.end()
        assertEquals(1, encoder.ended)
        assertEquals(listOf("init.mp4", "seg-1.m4s", "seg-2.m4s"), given.map { it.name })
        assertEquals(4, Mp4Parse.parse(*given.toTypedArray()).samples.size)
    }

    @Test
    fun case_cbc4b7c24aa0_stoppingTheSourceStopsTheDeviceAndTheEncoderAndNothingIsGivenAfterwards() {
        val source = source()
        source.start { given.add(it) }
        device.deliver(unit(0))
        source.stop()
        assertEquals(1, device.stopped)
        assertEquals(1, encoder.stopped)
        val before = given.size
        for (n in 1 until 8) device.deliver(unit(n))
        device.end()
        assertEquals(before, given.size)
    }

    @Test
    fun case_cbc4b7c24aa0_aSegmentOfTheConfiguredDurationHasAsManySamplesAsThatDurationNeeds() {
        // 2000 ms at 48 kHz are 94 access units (93.75 rounded up), 1000 ms at 8 kHz are 8
        assertEquals(94, CaptureMediaSource.samplesPerSegment(48000, 2000))
        assertEquals(8, CaptureMediaSource.samplesPerSegment(8000, 1000))
        assertEquals(1, CaptureMediaSource.samplesPerSegment(8000, 1))
        assertEquals(2000, CaptureMediaSource.DEFAULT_SEGMENT_MILLIS)
    }
}
