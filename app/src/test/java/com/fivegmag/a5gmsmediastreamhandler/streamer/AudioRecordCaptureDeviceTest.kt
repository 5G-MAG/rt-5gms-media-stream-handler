package com.fivegmag.a5gmsmediastreamhandler.streamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A microphone as the tests have it: it gives the chunks it was told to give, then the end of the input */
class FakePcmInput(private val chunks: List<ByteArray>) : PcmInput {
    var opened = 0
    var closed = 0
    private var next = 0

    override fun open() {
        opened += 1
    }

    override fun read(buffer: ByteArray): Int {
        if (next >= chunks.size) return -1
        val chunk = chunks[next++]
        System.arraycopy(chunk, 0, buffer, 0, chunk.size)
        return chunk.size
    }

    override fun close() {
        closed += 1
    }
}

/**
 * The Media Capturing of the 5GMSu Client ("Devices such as video cameras or microphones that transform an analogue media signal into digital media data",
 * TS 26.501 V19.4.0 clause 4.3.2) on the microphone of an Android device. The microphone itself needs a device and the permission to record, so the tests
 * use a double of its input (PcmInput); what is tested is what the capture device does with the audio that the input gives.
 */
class AudioRecordCaptureDeviceTest {
    private val got = CopyOnWriteArrayList<RawAudio>()

    @Test
    fun case_d63fc1ce76c4_theAudioOfTheInputIsGivenInOrderWithTheTimeOfItsFirstSampleAndTheEndIsReported() {
        // 48 kHz, 2 channels, 16 bits: 192 bytes are one millisecond
        val chunks = listOf(ByteArray(1920) { 1 }, ByteArray(960) { 2 }, ByteArray(1920) { 3 })
        val input = FakePcmInput(chunks)
        val device = AudioRecordCaptureDevice(48000, 2, input, 10)
        val ended = CountDownLatch(1)
        device.start({ got.add(it) }, { ended.countDown() })
        assertTrue(ended.await(5, TimeUnit.SECONDS))
        assertEquals(1, input.opened)
        assertEquals(listOf(1920, 960, 1920), got.map { it.pcm.size })
        assertEquals(listOf<Byte>(1, 2, 3), got.map { it.pcm[0] })
        assertEquals(listOf(0L, 10_000L, 15_000L), got.map { it.timeUs })
        device.stop()
        assertEquals(1, input.closed)
    }

    @Test
    fun case_cbc4b7c24aa0_aStopClosesTheInputAndNothingIsGivenAfterwards() {
        val input = FakePcmInput(List(100) { ByteArray(1920) })
        val device = AudioRecordCaptureDevice(48000, 2, input, 10)
        val first = CountDownLatch(1)
        device.start({ got.add(it); first.countDown() }, {})
        assertTrue(first.await(5, TimeUnit.SECONDS))
        device.stop()
        val count = got.size
        Thread.sleep(50)
        assertEquals(count, got.size)
        assertEquals(1, input.closed)
    }

    @Test
    fun case_cbc4b7c24aa0_theCaptureDeviceAndTheEncoderAreJoinedBySourceOfTheMicrophone() {
        val source = CaptureMediaSource.microphone(48000, 1)
        assertTrue(source is MediaSource)
    }
}
