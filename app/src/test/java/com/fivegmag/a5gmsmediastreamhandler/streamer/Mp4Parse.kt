package com.fivegmag.a5gmsmediastreamhandler.streamer

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import java.io.ByteArrayOutputStream

/** One sample that the Media3 extractor read from a fragmented MP4 stream */
class ParsedSample(val timeUs: Long, val flags: Int, val data: ByteArray)

/** The track format and the samples that the Media3 extractor reads from a fragmented MP4 stream: the check that a stream written by the Media Streamer can be played */
class ParsedTrack {
    var format: Format? = null
    var tracks = 0
    val samples = ArrayList<ParsedSample>()
}

@UnstableApi
object Mp4Parse {
    /** Reads [objects] (the initialization segment first, then the media segments) as one stream with the fragmented MP4 extractor of Media3 */
    fun parse(vararg objects: MediaObject): ParsedTrack {
        val bytes = ByteArrayOutputStream().also { out -> objects.forEach { out.write(it.data) } }.toByteArray()
        val parsed = ParsedTrack()
        val data = ByteArrayOutputStream()
        val trackOutput = object : TrackOutput {
            override fun format(format: Format) {
                parsed.format = format
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                val buffer = ByteArray(length)
                val read = input.read(buffer, 0, length)
                if (read != C.RESULT_END_OF_INPUT) data.write(buffer, 0, read)
                return read
            }

            override fun sampleData(data2: ParsableByteArray, length: Int, sampleDataPart: Int) {
                val buffer = ByteArray(length)
                data2.readBytes(buffer, 0, length)
                data.write(buffer)
            }

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                val all = data.toByteArray()
                val start = all.size - size - offset
                parsed.samples.add(ParsedSample(timeUs, flags, all.copyOfRange(start, start + size)))
            }
        }
        val extractor = FragmentedMp4Extractor()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                parsed.tracks++
                return trackOutput
            }

            override fun endTracks() {}
            override fun seekMap(seekMap: SeekMap) {}
        })
        val reader = object : DataReader {
            var position = 0
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= bytes.size) return C.RESULT_END_OF_INPUT
                val n = minOf(length, bytes.size - position)
                System.arraycopy(bytes, position, buffer, offset, n)
                position += n
                return n
            }
        }
        val input = DefaultExtractorInput(reader, 0, bytes.size.toLong())
        val position = PositionHolder()
        while (extractor.read(input, position) != Extractor.RESULT_END_OF_INPUT) {
            // reads until the end of the stream
        }
        return parsed
    }
}
