package com.alert360.core

import com.alert360.core.insv.Insv
import com.alert360.core.insv.InsvMetadata
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InsvTest {
    // --- tiny protobuf writer for fixtures ---
    private fun varint(out: ByteArrayOutputStream, v: Long) {
        var x = v
        while (true) {
            if (x and 0x7fL.inv() == 0L) { out.write(x.toInt()); return }
            out.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7
        }
    }
    private fun pbVarint(out: ByteArrayOutputStream, field: Int, v: Long) { varint(out, (field.toLong() shl 3) or 0); varint(out, v) }
    private fun pbBytes(out: ByteArrayOutputStream, field: Int, b: ByteArray) { varint(out, (field.toLong() shl 3) or 2); varint(out, b.size.toLong()); out.write(b) }
    private fun pbDouble(out: ByteArrayOutputStream, field: Int, d: Double) {
        varint(out, (field.toLong() shl 3) or 1)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(d).array())
    }

    private fun metadata(): ByteArray {
        val o = ByteArrayOutputStream()
        pbBytes(o, 1, "IAXXXX".toByteArray())
        pbBytes(o, 2, "Insta360 X5".toByteArray())
        pbBytes(o, 3, "v1.2.3".toByteArray())
        pbBytes(o, 5, "2_1_2_3".toByteArray())
        pbVarint(o, 7, 1765450000000)
        val dim = ByteArrayOutputStream(); pbVarint(dim, 1, 3840); pbVarint(dim, 2, 3840)
        pbBytes(o, 19, dim.toByteArray())
        pbVarint(o, 20, 30)
        pbDouble(o, 25, 15.5)
        pbVarint(o, 62, 0)
        pbVarint(o, 79, 2)
        pbVarint(o, 80, 1)
        pbVarint(o, 131, 4)
        pbVarint(o, 999, 5) // unknown field
        return o.toByteArray()
    }

    private fun gyro(n: Int): ByteArray {
        val b = ByteBuffer.allocate(n * 56).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            b.putLong(1000L + i * 2) // ms
            b.putDouble(0.0); b.putDouble(0.0); b.putDouble(1.0) // acc (g)
            b.putDouble(0.01 * i); b.putDouble(0.0); b.putDouble(0.0) // gyro rad/s
        }
        return b.array()
    }

    private fun gps(): ByteArray {
        val b = ByteBuffer.allocate(53).order(ByteOrder.LITTLE_ENDIAN)
        b.putLong(1765450000); b.putShort(500); b.put('A'.code.toByte())
        b.putDouble(30.25); b.put('N'.code.toByte()); b.putDouble(97.75); b.put('W'.code.toByte())
        b.putDouble(20.0); b.putDouble(90.0); b.putDouble(150.0)
        return b.array()
    }

    private fun footer(trailerSize: Int, version: Int = 3): ByteArray {
        val b = ByteBuffer.allocate(Insv.FOOTER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.put(ByteArray(32)); b.putInt(trailerSize); b.putInt(version); b.put(Insv.MAGIC.toByteArray())
        return b.array()
    }

    private fun desc(format: Int, id: Int, size: Int): ByteArray =
        ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).put(format.toByte()).put(id.toByte()).putInt(size).array()

    /** Old layout: records with descriptors, walked from the end. */
    private fun legacyFile(): ByteArray {
        val mp4 = ByteArray(1000) { 7 }
        val trailer = ByteArrayOutputStream()
        val records = listOf(Triple(1, 1, metadata()), Triple(3, 0, gyro(10)), Triple(7, 0, gps()))
        for ((id, fmt, data) in records) { trailer.write(data); trailer.write(desc(fmt, id, data.size)) }
        val size = trailer.size() + Insv.FOOTER_SIZE
        return mp4 + trailer.toByteArray() + footer(size)
    }

    /** X4/X5 layout: packed records then an Offsets table as the last record. */
    private fun tableFile(): ByteArray {
        val mp4 = ByteArray(500) { 1 }
        val trailer = ByteArrayOutputStream()
        val entries = mutableListOf<IntArray>()
        for ((id, fmt, data) in listOf(Triple(1, 1, metadata()), Triple(3, 0, gyro(5)))) {
            val off = trailer.size()
            trailer.write(data); trailer.write(desc(fmt, id, data.size))
            entries += intArrayOf(id, fmt, data.size, off)
        }
        val table = ByteBuffer.allocate(10 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (e in entries) { table.put(e[0].toByte()); table.put(e[1].toByte()); table.putInt(e[2]); table.putInt(e[3]) }
        // Two empty slots, as real tables have one slot per type.
        repeat(2) { table.put(0); table.put(0); table.putInt(0); table.putInt(0) }
        trailer.write(table.array()); trailer.write(desc(0, 0, table.capacity()))
        val size = trailer.size() + Insv.FOOTER_SIZE
        return mp4 + trailer.toByteArray() + footer(size)
    }

    @Test
    fun noTrailerOnPlainMp4() {
        assertNull(Insv.readTrailer(Insv.BytesSource(ByteArray(200))))
    }

    @Test
    fun walksLegacyDescriptors() {
        val bytes = legacyFile()
        val t = assertNotNull(Insv.readTrailer(Insv.BytesSource(bytes)))
        assertEquals(listOf(1, 3, 7), t.records.map { it.id })
        assertEquals(1000L, t.start)
        val src = Insv.BytesSource(bytes)
        val meta = InsvMetadata.decode(src.read(t.find(1)!!.fileOffset, t.find(1)!!.size))
        assertEquals("Insta360 X5", meta.cameraType)
        assertEquals(3840, meta.width)
        assertEquals(30, meta.frameRate)
        assertEquals(15.5, meta.rollingShutterTimeMs)
        assertEquals(2, meta.panoRecordType)
        assertEquals(4, meta.streamType)
        assertEquals(1, meta.unknownFieldCount)
        assertEquals(1, meta.lens0Track(2), "X5 with TRACK0_STREAM10 has lens 0 on track 1")
        val g = Insv.decodeGyro(src.read(t.find(3)!!.fileOffset, t.find(3)!!.size), rawGyro = false)
        assertEquals(10, g.size)
        assertEquals(1.0, g[0].timeS, 1e-9)
        assertEquals(1.0, g[0].az, 1e-9)
        val fix = Insv.decodeGps(src.read(t.find(7)!!.fileOffset, t.find(7)!!.size)).single()
        assertTrue(fix.valid)
        assertEquals(-97.75, fix.lon, 1e-9)
        assertEquals(30.25, fix.lat, 1e-9)
    }

    @Test
    fun readsOffsetsTable() {
        val bytes = tableFile()
        val t = assertNotNull(Insv.readTrailer(Insv.BytesSource(bytes)))
        assertEquals(setOf(0, 1, 3), t.records.map { it.id }.toSet())
        val g = t.find(3)!!
        assertEquals(5 * 56, g.size)
        val meta = InsvMetadata.decode(Insv.BytesSource(bytes).read(t.find(1)!!.fileOffset, t.find(1)!!.size))
        assertEquals("v1.2.3", meta.firmware)
    }

    @Test
    fun rawGyroScaling() {
        val b = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        b.putLong(5000)
        // acc x = +16384 -> 8 g at ±16 g range; gyro x = -16384 -> -1000 dps at 2000 dps
        b.putShort((32768 + 16384).toShort()); b.putShort(32768.toShort()); b.putShort(32768.toShort())
        b.putShort((32768 - 16384).toShort()); b.putShort(32768.toShort()); b.putShort(32768.toShort())
        val s = Insv.decodeGyro(b.array(), rawGyro = true).single()
        assertEquals(8.0, s.ax, 1e-9)
        assertEquals(-1000.0, s.gx, 1e-9)
    }
}
