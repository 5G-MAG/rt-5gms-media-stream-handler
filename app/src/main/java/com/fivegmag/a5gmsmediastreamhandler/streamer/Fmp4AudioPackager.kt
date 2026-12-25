package com.fivegmag.a5gmsmediastreamhandler.streamer

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * The encapsulation of encoded AAC audio into an initialization segment and media segments (fragmented MP4, one audio track), the form in which the Media
 * Upstream Client pushes the encoded media data to the 5GMSu AS ("Media Upstream Client: encapsulates encoded media data and pushes it upstream to the 5GMSu AS
 * in real time or non-real time", TS 26.501 clause 4.3.2). The samples are access units of AAC-LC as the encoder gives them (no ADTS header); an access unit is
 * [SAMPLES_PER_FRAME] samples of the audio long.
 *
 * Implementation choice (the specification is silent): the container (the specification of the contribution protocol, clause 10.4.2 of TS 26.512, names the
 * DASH-IF ingest specification, which is not among the pinned ones, and no pinned text defines a segment format), so the smallest that a DASH or HLS player reads:
 * the initialization segment "init.mp4" and the media segments "seg-1.m4s", "seg-2.m4s" and so on, each with [samplesPerSegment] samples (the last one may have
 * fewer, see [flush]), media type audio/mp4, the movie and track timescale equal to the sampling rate, the first sample at time zero.
 */
class Fmp4AudioPackager(
    private val sampleRate: Int,
    private val channelCount: Int,
    private val audioSpecificConfig: ByteArray,
    private val samplesPerSegment: Int
) {
    private val pending = ArrayList<ByteArray>()
    private var sequence = 0
    private var decodeTime = 0L

    init {
        require(sampleRate > 0 && channelCount > 0 && samplesPerSegment > 0 && audioSpecificConfig.size in 1..100)
    }

    /** The object that tells the player what the track is: the sampling rate, the channels and the AudioSpecificConfig of the encoder */
    fun initializationSegment(): MediaObject = MediaObject("init.mp4", AUDIO_MP4, ftyp() + moov())

    /** Adds the next access unit; the media segment is given when it is complete, else null */
    fun add(accessUnit: ByteArray): MediaObject? {
        pending.add(accessUnit)
        return if (pending.size >= samplesPerSegment) flush() else null
    }

    /** The media segment of the access units added since the last one (for the end of the stream); null when there are none */
    fun flush(): MediaObject? {
        if (pending.isEmpty()) return null
        sequence += 1
        val samples = ArrayList(pending)
        pending.clear()
        val data = fragment(sequence, decodeTime, samples)
        decodeTime += samples.size.toLong() * SAMPLES_PER_FRAME
        return MediaObject("seg-$sequence.m4s", AUDIO_MP4, data)
    }

    private fun ftyp() = box("ftyp") { writeType("iso6"); writeInt(1); writeType("iso6"); writeType("mp41") }

    private fun moov() = box("moov") {
        write(box("mvhd") {
            writeInt(0) // version 0, flags 0
            writeInt(0); writeInt(0) // creation and modification time
            writeInt(sampleRate); writeInt(0) // timescale, duration (unknown: the stream is live)
            writeInt(0x00010000); writeShort(0x0100); writeShort(0); writeInt(0); writeInt(0) // rate, volume, reserved
            matrix(this)
            repeat(6) { writeInt(0) }
            writeInt(2) // next track id
        })
        write(trak())
        write(box("mvex") {
            write(box("trex") {
                writeInt(0); writeInt(TRACK_ID); writeInt(1); writeInt(SAMPLES_PER_FRAME); writeInt(0); writeInt(0)
            })
        })
    }

    private fun trak() = box("trak") {
        write(box("tkhd") {
            writeInt(0x00000007) // version 0, flags: enabled, in movie, in preview
            writeInt(0); writeInt(0); writeInt(TRACK_ID); writeInt(0); writeInt(0) // times, track id, reserved, duration
            writeInt(0); writeInt(0) // reserved
            writeShort(0); writeShort(0); writeShort(0x0100); writeShort(0) // layer, alternate group, volume, reserved
            matrix(this)
            writeInt(0); writeInt(0) // width, height
        })
        write(box("mdia") {
            write(box("mdhd") {
                writeInt(0); writeInt(0); writeInt(0); writeInt(sampleRate); writeInt(0)
                writeShort(0x55C4); writeShort(0) // language "und", pre-defined
            })
            write(box("hdlr") {
                writeInt(0); writeInt(0); writeType("soun"); writeInt(0); writeInt(0); writeInt(0)
                write("SoundHandler".toByteArray()); writeByte(0)
            })
            write(box("minf") {
                write(box("smhd") { writeInt(0); writeShort(0); writeShort(0) })
                write(box("dinf") { write(box("dref") { writeInt(0); writeInt(1); write(box("url ") { writeInt(1) }) }) })
                write(box("stbl") {
                    write(box("stsd") { writeInt(0); writeInt(1); write(mp4a()) })
                    write(box("stts") { writeInt(0); writeInt(0) })
                    write(box("stsc") { writeInt(0); writeInt(0) })
                    write(box("stsz") { writeInt(0); writeInt(0); writeInt(0) })
                    write(box("stco") { writeInt(0); writeInt(0) })
                })
            })
        })
    }

    private fun mp4a() = box("mp4a") {
        repeat(6) { writeByte(0) }
        writeShort(1) // data reference index
        writeInt(0); writeInt(0) // version, revision and vendor
        writeShort(channelCount); writeShort(16); writeShort(0); writeShort(0)
        writeInt(sampleRate shl 16)
        write(esds())
    }

    private fun esds() = box("esds") {
        writeInt(0)
        val decoderSpecific = descriptor(0x05, audioSpecificConfig)
        val decoderConfig = descriptor(0x04, ByteArrayOutputStream().also {
            DataOutputStream(it).apply { writeByte(0x40); writeByte(0x15); writeByte(0); writeByte(0); writeByte(0); writeInt(0); writeInt(0) }
            it.write(decoderSpecific)
        }.toByteArray())
        val slConfig = descriptor(0x06, byteArrayOf(0x02))
        write(descriptor(0x03, byteArrayOf(0, 0, 0) + decoderConfig + slConfig))
    }

    private fun fragment(number: Int, baseTime: Long, samples: List<ByteArray>): ByteArray {
        val moofSize = 8 + 16 + 8 + 16 + 20 + 20 + 8 * samples.size // the boxes moof, mfhd, traf, tfhd, tfdt and trun
        val moof = box("moof") {
            write(box("mfhd") { writeInt(0); writeInt(number) })
            write(box("traf") {
                write(box("tfhd") { writeInt(0x00020000); writeInt(TRACK_ID) }) // the base of the data offsets is the start of the moof
                write(box("tfdt") { writeInt(0x01000000); writeLong(baseTime) })
                write(box("trun") {
                    writeInt(0x00000301) // data offset, sample duration and sample size present
                    writeInt(samples.size)
                    writeInt(moofSize + 8)
                    for (sample in samples) { writeInt(SAMPLES_PER_FRAME); writeInt(sample.size) }
                })
            })
        }
        check(moof.size == moofSize) { "moof of ${moof.size} bytes, expected $moofSize" }
        val mdat = box("mdat") { samples.forEach { write(it) } }
        return moof + mdat
    }

    companion object {
        /** The length of an access unit of AAC-LC in samples of the audio */
        const val SAMPLES_PER_FRAME = 1024
        const val AUDIO_MP4 = "audio/mp4"
        private const val TRACK_ID = 1

        private fun matrix(out: DataOutputStream) {
            for (value in intArrayOf(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000)) out.writeInt(value)
        }

        private fun DataOutputStream.writeType(type: String) = write(type.toByteArray(Charsets.ISO_8859_1))

        private fun box(type: String, content: DataOutputStream.() -> Unit): ByteArray {
            val body = ByteArrayOutputStream()
            DataOutputStream(body).content()
            return ByteArrayOutputStream().also {
                DataOutputStream(it).apply { writeInt(8 + body.size()); writeType(type) }
                body.writeTo(it)
            }.toByteArray()
        }

        // the descriptors are short: the size is one byte
        private fun descriptor(tag: Int, payload: ByteArray): ByteArray {
            require(payload.size < 128)
            return byteArrayOf(tag.toByte(), payload.size.toByte()) + payload
        }
    }
}
