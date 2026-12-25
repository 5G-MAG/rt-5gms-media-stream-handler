package com.fivegmag.a5gmsmediastreamhandler.streamer

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/** The PCM input of a microphone, 16-bit samples interleaved, as [AudioRecordCaptureDevice] reads it: the platform one is [AudioRecordInput], a test uses a double */
interface PcmInput {
    /** Opens the microphone and starts recording */
    fun open()

    /** Fills [buffer] with the audio of the microphone, waiting for it; the number of bytes, or a negative number when there is no more audio */
    fun read(buffer: ByteArray): Int

    /** Stops recording and releases the microphone: a [read] that waits returns */
    fun close()
}

/**
 * The Media Capturing of the 5GMSu Client ("Devices such as video cameras or microphones that transform an analogue media signal into digital media data",
 * TS 26.501 clause 4.3.2) for a microphone: a thread reads chunks of [chunkMillis] of audio from the [input] and gives them, with the time of their first sample, to
 * the sink. It ends when the input has no more audio (the microphone does not end on its own; a file input would). [stop] closes the input, which unblocks the
 * read, and waits for the thread, so that nothing is given after it returns.
 *
 * Implementation choice (the specification is silent): chunks of 20 ms ([DEFAULT_CHUNK_MILLIS]), a size that the platform encoders take in one piece.
 */
class AudioRecordCaptureDevice(
    override val sampleRate: Int,
    override val channelCount: Int,
    private val input: PcmInput = AudioRecordInput(sampleRate, channelCount),
    private val chunkMillis: Int = DEFAULT_CHUNK_MILLIS
) : CaptureDevice {
    @Volatile
    private var running = false
    private var worker: Thread? = null

    @Synchronized
    override fun start(sink: (RawAudio) -> Unit, onEnd: () -> Unit) {
        input.open()
        running = true
        val bytesPerMillisecond = sampleRate.toLong() * channelCount * 2 / 1000
        val chunkBytes = (bytesPerMillisecond * chunkMillis).toInt()
        worker = Thread {
            var consumed = 0L
            while (running) {
                val buffer = ByteArray(chunkBytes)
                val read = input.read(buffer)
                if (!running) return@Thread
                if (read < 0) {
                    onEnd()
                    return@Thread
                }
                if (read == 0) continue
                sink(RawAudio(buffer.copyOf(read), consumed * 1000 / bytesPerMillisecond))
                consumed += read
            }
        }.also { it.isDaemon = true; it.start() }
    }

    @Synchronized
    override fun stop() {
        running = false
        input.close()
        worker?.let { if (Thread.currentThread() !== it) it.join(JOIN_MILLIS) }
        worker = null
    }

    companion object {
        const val DEFAULT_CHUNK_MILLIS = 20
        private const val JOIN_MILLIS = 1000L
    }
}

/**
 * The microphone of the device through AudioRecord (16-bit PCM, one or two channels). The application that embeds the Media Stream Handler has to hold the
 * permission to record audio (RECORD_AUDIO, a runtime permission that only the application can ask the user for): the Media Stream Handler declares none,
 * so that an application that does not capture does not get it, and open() fails with a SecurityException when it is missing.
 */
class AudioRecordInput(private val sampleRate: Int, private val channelCount: Int) : PcmInput {
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    @Synchronized
    override fun open() {
        require(channelCount in 1..2) { "the microphone gives one or two channels, not $channelCount" }
        val channels = if (channelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val minimum = AudioRecord.getMinBufferSize(sampleRate, channels, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "the microphone does not give $sampleRate Hz with $channelCount channels" }
        val made = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channels, AudioFormat.ENCODING_PCM_16BIT, minimum * 2)
        check(made.state == AudioRecord.STATE_INITIALIZED) { "the microphone could not be initialized" }
        made.startRecording()
        record = made
    }

    override fun read(buffer: ByteArray): Int = record?.read(buffer, 0, buffer.size) ?: -1

    @Synchronized
    override fun close() {
        record?.let {
            it.stop()
            it.release()
        }
        record = null
    }
}
