package com.alert360.core.insv

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reader for the proprietary trailer Insta360 appends to `.insv` videos,
 * `.insp` photos and `.lrv` proxies. The rest of an `.insv` is a normal MP4
 * (ISO BMFF) that MediaExtractor/ffmpeg can open; the trailer sits after the
 * last MP4 box and players ignore it.
 *
 * Layout (all little-endian), read from the END of the file:
 *
 * ```
 * ... MP4 boxes ... | record data | 6-byte descriptor | ... | record data | 6-byte descriptor | 72-byte footer
 *
 * footer   = 32 bytes padding | u32 trailer_size | u32 version | 32 ASCII bytes "8db42d694ccc418790edff439fe026bf"
 * descr    = u8 format | u8 record_id | u32 record_size     (record data immediately precedes its descriptor)
 * ```
 *
 * `trailer_size` counts from the first record byte to the end of the file,
 * footer included. On X4/X5 files the record nearest the footer is an
 * Offsets table (id 0) of 10-byte entries `u8 id | u8 format | u32 size | u32 offset`
 * with offsets relative to the trailer start; older files are walked
 * descriptor by descriptor towards the front.
 *
 * Reverse-engineered by the Gyroflow project (telemetry-parser,
 * MIT/Apache-2.0); see docs/INSTA360_FILE_FORMAT.md for the full write-up.
 */
object Insv {
    const val MAGIC = "8db42d694ccc418790edff439fe026bf"
    const val FOOTER_SIZE = 32 + 4 + 4 + 32
    private const val DESCRIPTOR_SIZE = 6
    private const val MAX_RECORDS = 256

    object RecordType {
        const val OFFSETS = 0
        const val METADATA = 1
        const val THUMBNAIL = 2
        const val GYRO = 3
        const val EXPOSURE = 4
        const val THUMBNAIL_EXT = 5
        const val TIMELAPSE_TIMESTAMP = 6
        const val GPS = 7
        const val STAR_NUM = 8
        const val AAA_DATA = 9
        const val HIGHLIGHTS = 10
        const val AAA_SIMULATION = 11
        const val EXPOSURE_SECONDARY = 12
        const val MAGNETIC = 13
        const val EULER = 14
        const val SECONDARY_GYRO = 15
        const val SPEED = 16
        const val TBOX = 17
        const val EDITOR = 18
        const val TIMELAPSE_QUAT = 24
        const val QUATERNION = 25
        const val ONLINE_QUATERNION = 51
        const val SENSOR_TEMPERATURE = 53
        const val TIME_MAP = 128

        fun name(id: Int): String = when (id) {
            OFFSETS -> "offsets"; METADATA -> "metadata"; THUMBNAIL -> "thumbnail"; GYRO -> "gyro"
            EXPOSURE -> "exposure"; THUMBNAIL_EXT -> "thumbnail_ext"; TIMELAPSE_TIMESTAMP -> "timelapse_timestamp"
            GPS -> "gps"; STAR_NUM -> "star_num"; AAA_DATA -> "3a_data"; HIGHLIGHTS -> "highlights"
            AAA_SIMULATION -> "3a_simulation"; EXPOSURE_SECONDARY -> "exposure_vin1"; MAGNETIC -> "magnetic"
            EULER -> "euler"; SECONDARY_GYRO -> "secondary_gyro"; SPEED -> "speed"; TBOX -> "tbox"
            EDITOR -> "editor"; TIMELAPSE_QUAT -> "timelapse_quaternion"; QUATERNION -> "quaternion"
            ONLINE_QUATERNION -> "online_quaternion"; SENSOR_TEMPERATURE -> "sensor_temperature"
            TIME_MAP -> "time_map"
            else -> "unknown_$id"
        }
    }

    object RecordFormat {
        const val BINARY = 0
        const val PROTOBUF = 1
        const val JSON = 2
    }

    /** Where one record's bytes are, as an absolute file offset. */
    data class RecordRef(val id: Int, val format: Int, val fileOffset: Long, val size: Int)

    data class Trailer(val version: Int, val size: Long, val start: Long, val records: List<RecordRef>) {
        fun find(id: Int) = records.firstOrNull { it.id == id }
    }

    /** Random-access byte source so the parser works on files and in-memory test data. */
    interface Source {
        val length: Long
        fun read(offset: Long, size: Int): ByteArray
    }

    class FileSource(private val raf: RandomAccessFile) : Source {
        override val length: Long get() = raf.length()
        override fun read(offset: Long, size: Int): ByteArray {
            val b = ByteArray(size)
            raf.seek(offset)
            raf.readFully(b)
            return b
        }
    }

    class BytesSource(private val bytes: ByteArray) : Source {
        override val length: Long get() = bytes.size.toLong()
        override fun read(offset: Long, size: Int) = bytes.copyOfRange(offset.toInt(), offset.toInt() + size)
    }

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    fun hasTrailer(src: Source): Boolean {
        if (src.length < FOOTER_SIZE) return false
        return String(src.read(src.length - 32, 32), Charsets.US_ASCII) == MAGIC
    }

    fun readTrailer(src: Source): Trailer? {
        if (!hasTrailer(src)) return null
        val len = src.length
        val footer = le(src.read(len - FOOTER_SIZE, FOOTER_SIZE))
        val size = footer.getInt(32).toLong() and 0xffffffffL
        val version = footer.getInt(36)
        if (size < FOOTER_SIZE || size > len) return null
        val start = len - size

        // Last record's descriptor sits just before the footer.
        var cursor = len - FOOTER_SIZE // end of the region still to walk
        val firstDesc = le(src.read(cursor - DESCRIPTOR_SIZE, DESCRIPTOR_SIZE))
        val firstFormat = firstDesc.get(0).toInt() and 0xff
        val firstId = firstDesc.get(1).toInt() and 0xff
        val firstSize = firstDesc.getInt(2)

        if (firstId == RecordType.OFFSETS && firstSize in 1..(cursor - DESCRIPTOR_SIZE - start)) {
            val table = le(src.read(cursor - DESCRIPTOR_SIZE - firstSize, firstSize))
            val refs = mutableListOf<RecordRef>()
            while (table.remaining() >= 10) {
                val id = table.get().toInt() and 0xff
                val format = table.get().toInt() and 0xff
                val rsize = table.getInt()
                val roff = table.getInt().toLong() and 0xffffffffL
                if (id == 0 || rsize <= 0) continue
                if (roff + rsize > size) continue
                refs += RecordRef(id, format, start + roff, rsize)
            }
            if (refs.isNotEmpty()) {
                refs += RecordRef(RecordType.OFFSETS, firstFormat, cursor - DESCRIPTOR_SIZE - firstSize, firstSize)
                return Trailer(version, size, start, refs.sortedBy { it.fileOffset })
            }
        }

        // Older layout: walk descriptors backwards.
        val refs = mutableListOf<RecordRef>()
        while (cursor - DESCRIPTOR_SIZE >= start && refs.size < MAX_RECORDS) {
            val d = le(src.read(cursor - DESCRIPTOR_SIZE, DESCRIPTOR_SIZE))
            val format = d.get(0).toInt() and 0xff
            val id = d.get(1).toInt() and 0xff
            val rsize = d.getInt(2).toLong() and 0xffffffffL
            val dataStart = cursor - DESCRIPTOR_SIZE - rsize
            if (dataStart < start) break
            refs += RecordRef(id, format, dataStart, rsize.toInt())
            cursor = dataStart
        }
        return Trailer(version, size, start, refs.reversed())
    }

    fun open(file: File): Pair<RandomAccessFile, Trailer?> {
        val raf = RandomAccessFile(file, "r")
        return raf to readTrailer(FileSource(raf))
    }

    // ---- record decoders -------------------------------------------------

    data class ImuSample(val timeS: Double, val ax: Double, val ay: Double, val az: Double, val gx: Double, val gy: Double, val gz: Double)

    /**
     * Gyro record (id 3): repeated `u64 timestamp | 6 values`.
     * The timestamp is the camera clock; telemetry-parser divides it by 1000
     * to get seconds, so the raw unit is milliseconds (unverified on X5:
     * one telemetry-parser comment calls the same field µs). When the metadata says `is_raw_gyro`, the values are
     * u16 offset by 32768 (scale with gyro_range/acc_range); otherwise six f64:
     * accelerometer in g, then gyroscope in rad/s.
     */
    fun decodeGyro(data: ByteArray, rawGyro: Boolean, accRange: Double = 16.0, gyroRange: Double = 2000.0): List<ImuSample> {
        val b = le(data)
        val item = if (rawGyro) 8 + 6 * 2 else 8 + 6 * 8
        val out = ArrayList<ImuSample>(data.size / item)
        while (b.remaining() >= item) {
            val t = b.long.toDouble() / 1000.0
            if (rawGyro) {
                val v = DoubleArray(6) { (b.short.toInt() and 0xffff) - 32768.0 }
                val aS = accRange / 32768.0; val gS = gyroRange / 32768.0
                out += ImuSample(t, v[0] * aS, v[1] * aS, v[2] * aS, v[3] * gS, v[4] * gS, v[5] * gS)
            } else {
                out += ImuSample(t, b.double, b.double, b.double, b.double, b.double, b.double)
            }
        }
        return out
    }

    data class GpsFix(
        val unixTimeS: Double, val valid: Boolean, val lat: Double, val lon: Double,
        val speedMps: Double, val trackDeg: Double, val altitudeM: Double,
    )

    /** GPS record (id 7): 53-byte items, see docs/INSTA360_FILE_FORMAT.md. */
    fun decodeGps(data: ByteArray): List<GpsFix> {
        val b = le(data)
        val out = ArrayList<GpsFix>(data.size / 53)
        while (b.remaining() >= 53) {
            val secs = b.long.toDouble() + (b.short.toInt() and 0xffff) / 1000.0
            val fix = b.get().toInt().toChar()
            var lat = b.double
            val latDir = b.get().toInt().toChar()
            var lon = b.double
            val lonDir = b.get().toInt().toChar()
            val speed = b.double
            val track = b.double
            val alt = b.double
            if (latDir == 'S') lat = -kotlin.math.abs(lat)
            if (lonDir == 'W') lon = -kotlin.math.abs(lon)
            out += GpsFix(secs, fix == 'A', lat, lon, speed, track, alt)
        }
        return out
    }

    /** Exposure record (id 4): `u64 timestamp (ms, camera clock) | f64 shutter_s` per frame (18 bytes with a u16 AF code on AF lenses). */
    fun decodeExposure(data: ByteArray, afLens: Boolean = false): List<Pair<Double, Double>> {
        val b = le(data)
        val item = if (afLens) 18 else 16
        val out = ArrayList<Pair<Double, Double>>(data.size / item)
        while (b.remaining() >= item) {
            val t = b.long.toDouble() / 1000.0
            val e = b.double
            if (afLens) b.short
            out += t to e
        }
        return out
    }
}
