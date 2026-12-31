package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import java.nio.ByteBuffer

/**
 * The Segments of a presentation as the 5GMSd AS serves them: ISO BMFF (the CMAF encapsulation) with the subtitles of the presentation in TTML (stpp),
 * which the Media3 player plays without a decoder of the device. The initialization Segment has the movie box, a media Segment one movie fragment with
 * the TTML document of two seconds, whose text says which Segment it is. Written here, no media file is committed.
 */
object TtmlSegments {
    private fun int(v: Int): ByteArray = ByteBuffer.allocate(4).putInt(v).array()
    private fun long(v: Long): ByteArray = ByteBuffer.allocate(8).putLong(v).array()
    private fun short(v: Int): ByteArray = ByteBuffer.allocate(2).putShort(v.toShort()).array()
    private fun cstr(s: String): ByteArray = s.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
    private fun box(type: String, vararg payload: ByteArray): ByteArray {
        val body = payload.fold(ByteArray(0)) { all, part -> all + part }
        return int(8 + body.size) + type.toByteArray(Charsets.US_ASCII) + body
    }

    private fun matrix(): ByteArray = int(0x00010000) + int(0) + int(0) + int(0) + int(0x00010000) + int(0) + int(0) + int(0) + int(0x40000000)

    /** The initialization Segment: the movie box with one subtitle track whose sample entry is stpp */
    fun initSegment(): ByteArray {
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

    /** The media Segment [number] of two seconds (the first is at media time zero); its cue says [text] */
    fun mediaSegment(number: Int, text: String): ByteArray {
        val startMs = (number - 1) * 2000L
        val ttml = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">$text</p></div></body></tt>""".toByteArray()
        fun moof(dataOffset: Int): ByteArray {
            val tfhd = box("tfhd", int(0x020000), int(1))
            val tfdt = box("tfdt", int(0x01000000), long(startMs))
            val trun = box("trun", int(0x000301), int(1), int(dataOffset), int(2000), int(ttml.size))
            return box("moof", box("mfhd", int(0), int(number)), box("traf", tfhd, tfdt, trun))
        }
        val size = moof(0).size
        return moof(size + 8) + box("mdat", ttml)
    }
}
