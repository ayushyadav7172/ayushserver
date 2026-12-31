package com.ayushserver.studio

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShttpsMediaRouterTest {

    @Test
    fun parsesMultiAudioSubtitlesAndExcludesAttachedCoverArt() {
        val raw = JSONObject(
            """
            {
              "format": {
                "format_name": "matroska,webm",
                "duration": "5421.5"
              },
              "streams": [
                {
                  "index": 0,
                  "codec_type": "video",
                  "codec_name": "h264",
                  "width": 1920,
                  "height": 1080,
                  "pix_fmt": "yuv420p",
                  "avg_frame_rate": "24000/1001"
                },
                {
                  "index": 1,
                  "codec_type": "audio",
                  "codec_name": "ac3",
                  "channels": 6,
                  "channel_layout": "5.1(side)",
                  "sample_rate": "48000",
                  "disposition": { "default": 1 },
                  "tags": { "language": "hin", "title": "Hindi 5.1" }
                },
                {
                  "index": 2,
                  "codec_type": "audio",
                  "codec_name": "dts",
                  "channels": 6,
                  "sample_rate": "48000",
                  "disposition": { "default": 0 },
                  "tags": { "language": "eng", "title": "English DTS" }
                },
                {
                  "index": 3,
                  "codec_type": "subtitle",
                  "codec_name": "ass",
                  "tags": { "language": "eng", "title": "English ASS" }
                },
                {
                  "index": 4,
                  "codec_type": "subtitle",
                  "codec_name": "hdmv_pgs_subtitle",
                  "tags": { "language": "eng" }
                },
                {
                  "index": 5,
                  "codec_type": "video",
                  "codec_name": "png",
                  "disposition": { "attached_pic": 1 }
                }
              ]
            }
            """.trimIndent()
        )

        val meta = ShttpsMediaRouter.parseFfprobeJson(raw, "Movie.mkv")
        assertEquals(5421.5, meta.durationSec, 0.01)
        assertEquals("h264", meta.video?.codec)
        assertEquals(1920, meta.video?.width)
        assertEquals(2, meta.audioTracks.size)
        assertEquals("hin", meta.audioTracks[0].language)
        assertEquals("dts", meta.audioTracks[1].codec)
        assertEquals(2, meta.subtitleTracks.size)
        assertTrue(meta.subtitleTracks[0].isTextBased)
        assertFalse(meta.subtitleTracks[1].isTextBased)
        assertEquals(1, meta.attachedPictures)
        assertFalse(ShttpsMediaRouter.isDirectPlayEligible("Movie.mkv", meta))
        assertTrue(ShttpsMediaRouter.canRemuxVideoCopy(meta.video))
    }

    @Test
    fun buildsRemuxCommandForH264MkvWithSelectedAudioAndSeek() {
        val meta = ShttpsProbeSummary(
            durationSec = 3600.0,
            formatName = "matroska",
            video = ShttpsVideoMeta("h264", 1920, 1080, "24", "yuv420p", is10Bit = false),
            audioTracks = listOf(
                ShttpsAudioTrackMeta(1, 0, "hin", "Hindi", "ac3", 6, "5.1", "48000", isDefault = true),
                ShttpsAudioTrackMeta(2, 1, "eng", "English", "dts", 6, "5.1", "48000", isDefault = false)
            ),
            subtitleTracks = emptyList(),
            attachedPictures = 1
        )

        val cmd = ShttpsMediaRouter.buildFfmpegStreamCommand(
            ffmpegPath = "/usr/bin/ffmpeg",
            inputTarget = "/sdcard/Movies/Movie.mkv",
            meta = meta,
            audioIndex = 1,
            startSec = 1234.5,
            quality = "auto",
            isAudioOnlyFile = false
        )

        val ssIdx = cmd.indexOf("-ss")
        val inputIdx = cmd.indexOf("-i")
        assertTrue(ssIdx > 0 && ssIdx < inputIdx)
        assertEquals("1234.500", cmd[ssIdx + 1])
        assertTrue(cmd.contains("0:V:0?"))
        assertTrue(cmd.contains("0:a:1?"))
        assertEquals("copy", cmd[cmd.indexOf("-c:v") + 1])
        assertEquals("aac", cmd[cmd.indexOf("-c:a") + 1])
        assertEquals("2", cmd[cmd.indexOf("-ac") + 1])
        assertEquals("mp4", cmd[cmd.indexOf("-f") + 1])
        assertTrue(cmd.contains("frag_keyframe+empty_moov+default_base_moof"))
    }

    @Test
    fun buildsTranscodeCommandForHevc10BitAndSafHttpSeekable() {
        val meta = ShttpsProbeSummary(
            durationSec = 1800.0,
            formatName = "matroska",
            video = ShttpsVideoMeta("hevc", 3840, 2160, "24", "yuv420p10le", is10Bit = true),
            audioTracks = listOf(
                ShttpsAudioTrackMeta(1, 0, "eng", "", "eac3", 6, "5.1", "48000", isDefault = true)
            ),
            subtitleTracks = emptyList(),
            attachedPictures = 0
        )

        val cmd = ShttpsMediaRouter.buildFfmpegStreamCommand(
            ffmpegPath = "/usr/bin/ffmpeg",
            inputTarget = "http://127.0.0.1:5000/api/shttps-media/internal-raw?token=abc&path=%2FM.mkv",
            meta = meta,
            audioIndex = 0,
            startSec = 0.0,
            quality = "720p",
            isAudioOnlyFile = false
        )

        val hardware = ShttpsMediaRouter.buildFfmpegStreamCommand(
            "ffmpeg", "clip.mkv", meta, 0, 0.0, "720p", false, hardware = true
        )
        assertTrue(hardware.contains("h264_mediacodec"))
        assertTrue(hardware.contains("-ndk_codec"))
        assertTrue(hardware.contains("nv12"))
        assertFalse(hardware.contains("libx264"))
        assertEquals("2", cmd[cmd.indexOf("-threads") + 1])
        assertTrue(cmd.contains("-seekable"))
        assertEquals("libx264", cmd[cmd.indexOf("-c:v") + 1])
        assertEquals("scale=-2:720", cmd[cmd.indexOf("-vf") + 1])
        assertEquals("yuv420p", cmd[cmd.indexOf("-pix_fmt") + 1])
        assertEquals("aac", cmd[cmd.indexOf("-c:a") + 1])
    }

    @Test
    fun detectsDirectPlayForSingleStereoMp4AndRejectsMultiAudioMp4() {
        val singleMp4 = ShttpsProbeSummary(
            durationSec = 120.0,
            formatName = "mp4",
            video = ShttpsVideoMeta("h264", 1280, 720, "30", "yuv420p", is10Bit = false),
            audioTracks = listOf(ShttpsAudioTrackMeta(1, 0, "und", "", "aac", 2, "stereo", "48000", true)),
            subtitleTracks = emptyList(),
            attachedPictures = 0
        )
        assertTrue(ShttpsMediaRouter.isDirectPlayEligible("clip.mp4", singleMp4))

        val multiAudioMp4 = singleMp4.copy(
            audioTracks = listOf(
                ShttpsAudioTrackMeta(1, 0, "hin", "", "aac", 2, "stereo", "48000", true),
                ShttpsAudioTrackMeta(2, 1, "eng", "", "aac", 2, "stereo", "48000", false)
            )
        )
        assertFalse(ShttpsMediaRouter.isDirectPlayEligible("dual.mp4", multiAudioMp4))
    }
}
