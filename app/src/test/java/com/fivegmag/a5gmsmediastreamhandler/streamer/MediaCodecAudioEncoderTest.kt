package com.fivegmag.a5gmsmediastreamhandler.streamer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowMediaCodec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Media Encoder(s) of the 5GMSu Client ("Compresses the media data", TS 26.501 V19.4.0 clause 4.3.2) on the encoder that Android provides, MediaCodec. A
 * test cannot run a hardware AAC encoder; the encoder of Robolectric stands in for it and copies what it is given, which is enough to follow the audio
 * through the wiring: the configuration, the input, the access units that come out, the end of the stream.
 */
@RunWith(RobolectricTestRunner::class)
class MediaCodecAudioEncoderTest {
    private val configurations = CopyOnWriteArrayList<ByteArray>()
    private val samples = CopyOnWriteArrayList<ByteArray>()
    private val ended = CountDownLatch(1)
    private val listener = object : AudioEncoder.Listener {
        override fun onConfiguration(audioSpecificConfig: ByteArray) {
            configurations.add(audioSpecificConfig)
        }

        override fun onSample(accessUnit: ByteArray) {
            samples.add(accessUnit)
        }

        override fun onEnd() {
            ended.countDown()
        }
    }

    @Before
    fun codec() {
        ShadowMediaCodec.addEncoder(
            "audio/mp4a-latm",
            ShadowMediaCodec.CodecConfig(8192, 8192) { input, output -> output.put(input) }
        )
    }

    @Test
    fun case_d63fc1ce76c4_theAudioSpecificConfigFollowsTheSamplingRateAndTheChannels() {
        // object type 2 (AAC-LC), sampling frequency index, channel configuration
        assertArrayEquals(byteArrayOf(0x11, 0x90.toByte()), MediaCodecAudioEncoder.audioSpecificConfig(48000, 2))
        assertArrayEquals(byteArrayOf(0x12, 0x08), MediaCodecAudioEncoder.audioSpecificConfig(44100, 1))
        assertArrayEquals(byteArrayOf(0x15, 0x88.toByte()), MediaCodecAudioEncoder.audioSpecificConfig(8000, 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun case_d63fc1ce76c4_aSamplingRateThatAacLcDoesNotHaveIsRefused() {
        MediaCodecAudioEncoder.audioSpecificConfig(50000, 2)
    }

    @Test
    fun case_d63fc1ce76c4_theCodecIsConfiguredAsAnAacEncoderAndTheConfigurationIsGivenBeforeTheSamples() {
        val encoder = MediaCodecAudioEncoder(48000, 2, 64000)
        encoder.start(listener)
        assertEquals(1, configurations.size)
        assertArrayEquals(byteArrayOf(0x11, 0x90.toByte()), configurations[0])
        encoder.stop()
    }

    @Test
    fun case_d63fc1ce76c4_theAudioThatIsGivenComesOutAsAccessUnitsInOrderAndTheEndIsReported() {
        val encoder = MediaCodecAudioEncoder(48000, 2, 64000)
        encoder.start(listener)
        val first = ByteArray(400) { it.toByte() }
        val second = ByteArray(300) { (it * 2).toByte() }
        encoder.encode(RawAudio(first, 0))
        encoder.encode(RawAudio(second, 10_000))
        encoder.end()
        assertTrue("the end of the stream was not reported", ended.await(5, TimeUnit.SECONDS))
        assertEquals(2, samples.size)
        assertArrayEquals(first, samples[0])
        assertArrayEquals(second, samples[1])
        encoder.stop()
    }

    @Test
    fun case_cbc4b7c24aa0_afterAStopNothingIsGiven() {
        val encoder = MediaCodecAudioEncoder(48000, 2, 64000)
        encoder.start(listener)
        encoder.stop()
        encoder.encode(RawAudio(ByteArray(100), 0))
        Thread.sleep(100)
        assertEquals(0, samples.size)
    }
}
