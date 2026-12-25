package com.fivegmag.a5gmsmediastreamhandler.streamer

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer

/**
 * The Media Encoder of the 5GMSu Client ("Compresses the media data", TS 26.501 clause 4.3.2) on the encoder that Android provides: a [MediaCodec] that encodes
 * AAC-LC. The raw audio that [encode] gets is queued at the input of the codec, the access units that the codec gives are collected by a thread of its own and
 * given to the listener in order. The configuration of the stream (the AudioSpecificConfig of AAC-LC) is derived from the sampling rate and the channels that
 * were asked for and given when the encoder starts, so that it does not depend on when the codec reports its output format.
 *
 * Implementation choice (the specification is silent): AAC-LC at the bit rate [bitRate] (64000 bit/s unless the caller says otherwise) is the one audio
 * encoder that is offered, as the one that the platform encoders and the DASH and HLS players have in common.
 *
 * @param createCodec the codec that encodes AAC (the platform one by default)
 */
class MediaCodecAudioEncoder(
    private val sampleRate: Int,
    private val channelCount: Int,
    private val bitRate: Int = DEFAULT_BIT_RATE,
    private val createCodec: () -> MediaCodec = { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC) }
) : AudioEncoder {
    private var codec: MediaCodec? = null
    private var drain: Thread? = null

    @Volatile
    private var running = false

    @Synchronized
    override fun start(listener: AudioEncoder.Listener) {
        val configuration = audioSpecificConfig(sampleRate, channelCount)
        val made = createCodec()
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_SIZE)
        }
        made.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        made.start()
        codec = made
        running = true
        listener.onConfiguration(configuration)
        drain = Thread { drain(made, listener) }.also { it.isDaemon = true; it.start() }
    }

    override fun encode(audio: RawAudio) {
        val made = codec ?: return
        var offset = 0
        // the audio of one call may be longer than an input buffer of the codec: it is queued in pieces, the times of which follow the bytes
        val bytesPerMicrosecond = sampleRate.toLong() * channelCount * BYTES_PER_SAMPLE / 1_000_000.0
        while (offset < audio.pcm.size && running) {
            val index = try {
                made.dequeueInputBuffer(TIMEOUT_US)
            } catch (e: IllegalStateException) {
                return
            }
            if (index < 0) continue
            val buffer: ByteBuffer = made.getInputBuffer(index) ?: return
            buffer.clear()
            val length = minOf(buffer.remaining(), audio.pcm.size - offset)
            buffer.put(audio.pcm, offset, length)
            made.queueInputBuffer(index, 0, length, audio.timeUs + (offset / bytesPerMicrosecond).toLong(), 0)
            offset += length
        }
    }

    override fun end() {
        val made = codec ?: return
        while (running) {
            val index = try {
                made.dequeueInputBuffer(TIMEOUT_US)
            } catch (e: IllegalStateException) {
                return
            }
            if (index < 0) continue
            made.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return
        }
    }

    @Synchronized
    override fun stop() {
        running = false
        drain?.let { if (Thread.currentThread() !== it) it.join(JOIN_MILLIS) }
        drain = null
        codec?.let {
            try {
                it.stop()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "The audio encoder was not running when it was stopped")
            }
            it.release()
        }
        codec = null
    }

    private fun drain(made: MediaCodec, listener: AudioEncoder.Listener) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = try {
                made.dequeueOutputBuffer(info, TIMEOUT_US)
            } catch (e: IllegalStateException) {
                return
            }
            if (index < 0) continue // nothing yet, or a change of the output format that the configuration already says
            val unit = if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val buffer = made.getOutputBuffer(index)
                if (buffer == null) null else ByteArray(info.size).also { buffer.position(info.offset); buffer.get(it) }
            } else null
            val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            made.releaseOutputBuffer(index, false)
            if (running && unit != null) listener.onSample(unit)
            if (last) {
                if (running) listener.onEnd()
                return
            }
        }
    }

    companion object {
        private const val TAG = "5GMS-AudioEncoder"
        const val DEFAULT_BIT_RATE = 64000
        private const val MAX_INPUT_SIZE = 16384
        private const val BYTES_PER_SAMPLE = 2
        private const val TIMEOUT_US = 10_000L
        private const val JOIN_MILLIS = 1000L

        // the sampling frequency index of an AudioSpecificConfig
        private val SAMPLING_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        /**
         * The AudioSpecificConfig of AAC-LC (audio object type 2) for the sampling rate and the number of channels (1 to 6): the object type in five bits, the
         * index of the sampling frequency in four, the channel configuration in four and three bits of zero (frame length of 1024 samples, no core coder, no extension)
         */
        fun audioSpecificConfig(sampleRate: Int, channelCount: Int): ByteArray {
            val index = SAMPLING_RATES.indexOf(sampleRate)
            require(index >= 0) { "AAC-LC has no sampling rate of $sampleRate Hz" }
            require(channelCount in 1..6) { "AAC-LC channel configuration for $channelCount channels is not offered" }
            val bits = (2 shl 11) or (index shl 7) or (channelCount shl 3)
            return byteArrayOf((bits shr 8).toByte(), bits.toByte())
        }
    }
}
