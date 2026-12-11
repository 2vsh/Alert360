package com.alert360.core.insv

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal protobuf wire-format reader: enough to pull known fields out of
 * Insta360's `ExtraMetadata` message without generated code.
 */
class ProtoReader(private val buf: ByteArray, private var pos: Int = 0, private val end: Int = buf.size) {
    sealed interface Value {
        data class Varint(val v: Long) : Value
        data class Fixed64(val v: Long) : Value
        data class Fixed32(val v: Int) : Value
        data class Bytes(val v: ByteArray) : Value
    }

    fun hasMore() = pos < end

    private fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(pos < end) { "truncated varint" }
            val b = buf[pos++].toInt() and 0xff
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            require(shift < 64) { "varint too long" }
        }
    }

    /** Returns (fieldNumber, value) or throws on malformed input. */
    fun next(): Pair<Int, Value> {
        val key = varint()
        val field = (key ushr 3).toInt()
        return field to when ((key and 7).toInt()) {
            0 -> Value.Varint(varint())
            1 -> { require(pos + 8 <= end); val v = ByteBuffer.wrap(buf, pos, 8).order(ByteOrder.LITTLE_ENDIAN).long; pos += 8; Value.Fixed64(v) }
            2 -> { val n = varint().toInt(); require(n >= 0 && pos + n <= end) { "bad length" }; val v = buf.copyOfRange(pos, pos + n); pos += n; Value.Bytes(v) }
            5 -> { require(pos + 4 <= end); val v = ByteBuffer.wrap(buf, pos, 4).order(ByteOrder.LITTLE_ENDIAN).int; pos += 4; Value.Fixed32(v) }
            else -> throw IllegalArgumentException("unsupported wire type ${key and 7}")
        }
    }

    fun readAll(): Map<Int, List<Value>> {
        val m = LinkedHashMap<Int, MutableList<Value>>()
        while (hasMore()) {
            val (f, v) = next()
            m.getOrPut(f) { mutableListOf() } += v
        }
        return m
    }
}

/**
 * The fields of Insta360's `ExtraMetadata` (trailer record id 1, protobuf)
 * that matter for Alert360. Field numbers from telemetry-parser's
 * reverse-engineered schema (src/insta360/extra_info.rs).
 */
data class InsvMetadata(
    val serialNumber: String?,
    val cameraType: String?,
    val firmware: String?,
    val fileType: String?,
    /** Lens calibration strings; newest generation is preferred for stitching. */
    val offset: String?,
    val offsetV2: String?,
    val offsetV3: String?,
    val offsetV6: String?,
    val creationTimeMs: Long?,
    val totalTimeMs: Long?,
    val width: Int?,
    val height: Int?,
    val frameRate: Int?,
    val firstFrameTimestamp: Long?,
    val rollingShutterTimeMs: Double?,
    val isRawGyro: Boolean,
    val accRange: Int?,
    val gyroRange: Int?,
    /** 1 = split files (_00_/_10_), 2 = one file with two video tracks. */
    val panoRecordType: Int?,
    /** 1 = track 0 holds lens stream "10" (reversed), 2 = track 0 holds "00". */
    val multiTrackOrder: Int?,
    /** 1 single stream, 2 two files, 3 two tracks in lens order, 4 two tracks reversed. */
    val streamType: Int?,
    val fileGroupIndex: Int?,
    val fileGroupTotal: Int?,
    val fileGroupIdentify: String?,
    val unknownFieldCount: Int,
) {
    companion object {
        private val KNOWN = setOf(1, 2, 3, 4, 5, 7, 10, 19, 20, 24, 25, 26, 53, 54, 62, 65, 79, 80, 111, 131)

        fun decode(bytes: ByteArray): InsvMetadata {
            val m = ProtoReader(bytes).readAll()
            fun str(f: Int) = (m[f]?.lastOrNull() as? ProtoReader.Value.Bytes)?.v?.toString(Charsets.UTF_8)?.ifEmpty { null }
            fun varint(f: Int) = (m[f]?.lastOrNull() as? ProtoReader.Value.Varint)?.v
            fun dbl(f: Int) = (m[f]?.lastOrNull() as? ProtoReader.Value.Fixed64)?.v?.let { java.lang.Double.longBitsToDouble(it) }
            fun msg(f: Int) = (m[f]?.lastOrNull() as? ProtoReader.Value.Bytes)?.v?.let { runCatching { ProtoReader(it).readAll() }.getOrNull() }
            fun Map<Int, List<ProtoReader.Value>>.v(f: Int) = (this[f]?.lastOrNull() as? ProtoReader.Value.Varint)?.v
            fun Map<Int, List<ProtoReader.Value>>.s(f: Int) = (this[f]?.lastOrNull() as? ProtoReader.Value.Bytes)?.v?.toString(Charsets.UTF_8)

            val dim = msg(19)
            val gyroCfg = msg(65)
            val group = msg(26)
            return InsvMetadata(
                serialNumber = str(1),
                cameraType = str(2),
                firmware = str(3),
                fileType = str(4),
                offset = str(5),
                offsetV2 = str(53),
                offsetV3 = str(54),
                offsetV6 = str(111),
                creationTimeMs = varint(7),
                totalTimeMs = varint(10),
                width = dim?.v(1)?.toInt(),
                height = dim?.v(2)?.toInt(),
                frameRate = varint(20)?.toInt(),
                firstFrameTimestamp = varint(24),
                rollingShutterTimeMs = dbl(25),
                isRawGyro = (varint(62) ?: 0L) != 0L,
                accRange = gyroCfg?.v(1)?.toInt(),
                gyroRange = gyroCfg?.v(2)?.toInt(),
                panoRecordType = varint(79)?.toInt(),
                multiTrackOrder = varint(80)?.toInt(),
                streamType = varint(131)?.toInt(),
                fileGroupIndex = group?.v(2)?.toInt(),
                fileGroupTotal = group?.v(4)?.toInt(),
                fileGroupIdentify = group?.s(3),
                unknownFieldCount = m.keys.count { it !in KNOWN },
            )
        }
    }

    /**
     * Which video track holds the lens Insta360 calls stream "00" (lens 0)
     * in a two-track file. Mirrors telemetry-parser's StreamLayout logic.
     */
    fun lens0Track(videoTrackCount: Int): Int {
        if (videoTrackCount < 2) return 0
        val trackOrderBodies = setOf("Insta360 X4", "Insta360 X5", "Insta360 X4 Air", "Insta360 X6", "Antigravity A1", "Insta360 DM")
        val reversed = cameraType in trackOrderBodies && multiTrackOrder == 1
        return if (reversed) 1 else 0
    }
}

/** Parsed calibration (`offset*`) string: underscore-separated numbers, see docs. */
data class OffsetString(val raw: String, val numbers: List<Double>) {
    companion object {
        fun parse(raw: String?): OffsetString? {
            if (raw.isNullOrBlank()) return null
            val nums = raw.trim().split('_').mapNotNull { it.toDoubleOrNull() }
            return if (nums.isEmpty() || nums.any { !it.isFinite() }) null else OffsetString(raw, nums)
        }
    }
}
