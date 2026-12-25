package com.fivegmag.a5gmsmediastreamhandler.streamer

/** Digital audio that a capture device gives: 16-bit PCM samples, interleaved, little endian, with the time of its first sample in microseconds */
class RawAudio(val pcm: ByteArray, val timeUs: Long)

/**
 * The Media Capturing of the 5GMSu Client ("Devices such as video cameras or microphones that transform an analogue media signal into digital media data",
 * TS 26.501 clause 4.3.2) as the Media Streamer uses it: a device that gives raw audio. The microphone of an Android device is [AudioRecordCaptureDevice]; a
 * test uses a double.
 */
interface CaptureDevice {
    /** The sampling rate of the audio, in Hz */
    val sampleRate: Int

    /** The number of channels of the audio */
    val channelCount: Int

    /** Starts capturing: each piece of audio is given to [sink], from any thread; [onEnd] is called when the device has no more audio (it ended on its own) */
    fun start(sink: (RawAudio) -> Unit, onEnd: () -> Unit)

    /** Stops capturing and releases the device: nothing is given to the sink afterwards */
    fun stop()
}

/**
 * The Media Encoder(s) of the 5GMSu Client ("Compresses the media data", TS 26.501 clause 4.3.2): raw audio in, access units of AAC-LC out, in the order of
 * the input. The Android encoder is [MediaCodecAudioEncoder]; a test uses a double.
 */
interface AudioEncoder {
    interface Listener {
        /** The AudioSpecificConfig of the stream: given once, before the first access unit */
        fun onConfiguration(audioSpecificConfig: ByteArray)

        /** The next access unit, from any thread */
        fun onSample(accessUnit: ByteArray)

        /** All the input has been encoded and given: no access unit follows */
        fun onEnd()
    }

    fun start(listener: Listener)

    /** Encodes [audio]; the access units that result are given to the listener when they are ready */
    fun encode(audio: RawAudio)

    /** The end of the input: the encoder encodes what it holds, gives it and then calls [Listener.onEnd] */
    fun end()

    /** Stops the encoder and releases it: nothing is given to the listener afterwards */
    fun stop()
}

/**
 * A [MediaSource] that captures audio with a [CaptureDevice], compresses it with an [AudioEncoder] and encapsulates the access units with a [Fmp4AudioPackager]:
 * the Media Capturing, the Media Encoder(s) and the encapsulation of the Media Upstream Client of the 5GMSu Client (TS 26.501 clause 4.3.2), so that the
 * Media Streamer streams what the device captures. The initialization segment is given as soon as the encoder has told its configuration, a media segment each
 * time [segmentMillis] of audio is complete, and the rest of the audio as a last segment when the device ends on its own. A [stop] stops the device and the
 * encoder, and an object that was on its way is not given.
 *
 * Implementation choice (the specification is silent): the length of a segment ([DEFAULT_SEGMENT_MILLIS] unless the caller says otherwise) and, with it, the
 * container of the [Fmp4AudioPackager].
 */
class CaptureMediaSource(
    private val device: CaptureDevice,
    private val encoder: AudioEncoder,
    private val segmentMillis: Int = DEFAULT_SEGMENT_MILLIS
) : MediaSource {
    @Volatile
    private var generation = 0

    @Synchronized
    override fun start(sink: (MediaObject) -> Unit) {
        val mine = ++generation
        var packager: Fmp4AudioPackager? = null
        fun give(media: MediaObject?) {
            if (media != null && mine == generation) sink(media)
        }
        encoder.start(object : AudioEncoder.Listener {
            @Synchronized
            override fun onConfiguration(audioSpecificConfig: ByteArray) {
                val made = Fmp4AudioPackager(device.sampleRate, device.channelCount, audioSpecificConfig, samplesPerSegment(device.sampleRate, segmentMillis))
                packager = made
                give(made.initializationSegment())
            }

            @Synchronized
            override fun onSample(accessUnit: ByteArray) {
                give(packager?.add(accessUnit))
            }

            @Synchronized
            override fun onEnd() {
                give(packager?.flush())
            }
        })
        device.start({ audio -> if (mine == generation) encoder.encode(audio) }, { if (mine == generation) encoder.end() })
    }

    @Synchronized
    override fun stop() {
        generation++
        device.stop()
        encoder.stop()
    }

    companion object {
        const val DEFAULT_SEGMENT_MILLIS = 2000

        /** The capture source of the microphone of the device: [AudioRecordCaptureDevice] and the AAC-LC encoder of Android ([MediaCodecAudioEncoder]). The application needs the permission to record audio. */
        fun microphone(
            sampleRate: Int = 48000,
            channelCount: Int = 1,
            bitRate: Int = MediaCodecAudioEncoder.DEFAULT_BIT_RATE,
            segmentMillis: Int = DEFAULT_SEGMENT_MILLIS
        ): CaptureMediaSource =
            CaptureMediaSource(AudioRecordCaptureDevice(sampleRate, channelCount), MediaCodecAudioEncoder(sampleRate, channelCount, bitRate), segmentMillis)

        /** The number of access units of AAC-LC that [millis] of audio at [sampleRate] needs, at least one (rounded up) */
        fun samplesPerSegment(sampleRate: Int, millis: Int): Int {
            val samples = sampleRate.toLong() * millis / 1000
            return maxOf(1L, (samples + Fmp4AudioPackager.SAMPLES_PER_FRAME - 1) / Fmp4AudioPackager.SAMPLES_PER_FRAME).toInt()
        }
    }
}
