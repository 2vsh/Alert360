package com.alert360.core.insv

import com.alert360.core.alert.Json
import java.io.File

/**
 * `./gradlew :core:run --args="VID_20250101_120000_00_001.insv [--gyro] [--gps]"`
 *
 * Prints the Insta360 trailer of a file as JSON: records, key metadata,
 * IMU/GPS sample counts and time ranges. Useful to check what a given
 * camera/firmware writes before relying on it.
 */
fun main(args: Array<String>) {
    if (args.isEmpty()) {
        System.err.println("usage: insv-dump <file.insv|.insp|.lrv> [--gyro] [--gps]")
        kotlin.system.exitProcess(2)
    }
    val file = File(args[0])
    val showGyro = "--gyro" in args
    val showGps = "--gps" in args
    println(dump(file, showGyro, showGps))
}

fun dump(file: File, showGyro: Boolean = false, showGps: Boolean = false): String {
    val (raf, trailer) = Insv.open(file)
    raf.use {
        if (trailer == null) return Json.obj("file" to file.name, "insta360_trailer" to false)
        val src = Insv.FileSource(raf)
        val meta = trailer.find(Insv.RecordType.METADATA)?.let { runCatching { InsvMetadata.decode(src.read(it.fileOffset, it.size)) }.getOrNull() }
        val out = linkedMapOf<String, Any?>(
            "file" to file.name,
            "file_size" to raf.length(),
            "insta360_trailer" to true,
            "trailer_version" to trailer.version,
            "trailer_size" to trailer.size,
            "records" to trailer.records.map {
                mapOf("id" to it.id, "type" to Insv.RecordType.name(it.id), "format" to it.format, "offset" to it.fileOffset, "size" to it.size)
            },
        )
        if (meta != null) {
            out["metadata"] = mapOf(
                "camera_type" to meta.cameraType, "serial" to meta.serialNumber, "firmware" to meta.firmware,
                "file_type" to meta.fileType, "dimension" to listOf(meta.width, meta.height), "frame_rate" to meta.frameRate,
                "creation_time_ms" to meta.creationTimeMs, "total_time_ms" to meta.totalTimeMs,
                "first_frame_timestamp" to meta.firstFrameTimestamp, "rolling_shutter_ms" to meta.rollingShutterTimeMs,
                "is_raw_gyro" to meta.isRawGyro, "acc_range" to meta.accRange, "gyro_range" to meta.gyroRange,
                "pano_record_type" to meta.panoRecordType, "multi_track_order" to meta.multiTrackOrder,
                "stream_type" to meta.streamType, "lens0_track_if_two_tracks" to meta.lens0Track(2),
                "file_group" to listOf(meta.fileGroupIndex, meta.fileGroupTotal, meta.fileGroupIdentify),
                "offset" to meta.offset, "offset_v3" to meta.offsetV3, "offset_v6" to meta.offsetV6,
                "unknown_field_count" to meta.unknownFieldCount,
            ).filterValues { it != null }
        }
        trailer.find(Insv.RecordType.GYRO)?.let { r ->
            val s = Insv.decodeGyro(src.read(r.fileOffset, r.size), meta?.isRawGyro ?: false,
                (meta?.accRange ?: 16).toDouble(), (meta?.gyroRange ?: 2000).toDouble())
            out["imu"] = mapOf(
                "samples" to s.size,
                "t_first_s" to s.firstOrNull()?.timeS, "t_last_s" to s.lastOrNull()?.timeS,
                "rate_hz" to if (s.size > 1) (s.size - 1) / (s.last().timeS - s.first().timeS) else null,
            ).filterValues { it != null }
            if (showGyro) out["imu_head"] = s.take(20).map { listOf(it.timeS, it.ax, it.ay, it.az, it.gx, it.gy, it.gz) }
        }
        trailer.find(Insv.RecordType.GPS)?.let { r ->
            val g = Insv.decodeGps(src.read(r.fileOffset, r.size))
            out["gps"] = mapOf("fixes" to g.size, "valid" to g.count { it.valid })
            if (showGps) out["gps_all"] = g.map { listOf(it.unixTimeS, it.lat, it.lon, it.speedMps, it.trackDeg) }
        }
        return Json.value(out)
    }
}
