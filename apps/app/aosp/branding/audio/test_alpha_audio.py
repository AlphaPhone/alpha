from pathlib import Path
import struct
import unittest

AUDIO_DIR = Path(__file__).resolve().parent
BRANDING_DIR = AUDIO_DIR.parent

EXPECTED_TONES = {
    "Alpha_Ringtone.ogg": {
        "subdir": "ringtones",
        "prop": "ro.config.ringtone=Alpha_Ringtone.ogg",
        "title": "Alpha Ringtone",
        "loop": True,
        "min_duration_s": 2.5,
        "max_duration_s": 8.0,
    },
    "Alpha_Notification.ogg": {
        "subdir": "notifications",
        "prop": "ro.config.notification_sound=Alpha_Notification.ogg",
        "title": "Alpha Notification",
        "loop": False,
        "min_duration_s": 0.4,
        "max_duration_s": 3.0,
    },
    "Alpha_Alarm.ogg": {
        "subdir": "alarms",
        "prop": "ro.config.alarm_alert=Alpha_Alarm.ogg",
        "title": "Alpha Alarm",
        "loop": True,
        "min_duration_s": 2.0,
        "max_duration_s": 8.0,
    },
}


def parse_ogg_pages(data: bytes):
    pages = []
    offset = 0
    total = len(data)
    while offset < total:
        if offset + 27 > total or data[offset : offset + 4] != b"OggS":
            raise AssertionError(f"Invalid OggS page capture at byte {offset}")
        version = data[offset + 4]
        if version != 0:
            raise AssertionError(f"Unexpected OGG page version {version}")
        header_type = data[offset + 5]
        granule_pos = struct.unpack_from("<q", data, offset + 6)[0]
        num_segments = data[offset + 26]
        seg_table_end = offset + 27 + num_segments
        if seg_table_end > total:
            raise AssertionError("Truncated OGG segment table")
        body_len = sum(data[offset + 27 : seg_table_end])
        body_end = seg_table_end + body_len
        if body_end > total:
            raise AssertionError("Truncated OGG page body")
        pages.append((header_type, granule_pos, data[seg_table_end:body_end]))
        offset = body_end
    return pages


def parse_vorbis_comments(payload: bytes):
    idx = payload.find(b"\x03vorbis")
    if idx < 0:
        raise AssertionError("Missing Vorbis comment header packet")
    pos = idx + 7
    vendor_len = struct.unpack_from("<I", payload, pos)[0]
    pos += 4 + vendor_len
    comment_count = struct.unpack_from("<I", payload, pos)[0]
    pos += 4
    tags = {}
    for _ in range(comment_count):
        clen = struct.unpack_from("<I", payload, pos)[0]
        pos += 4
        entry = payload[pos : pos + clen].decode("utf-8")
        pos += clen
        if "=" in entry:
            k, v = entry.split("=", 1)
            tags[k.upper()] = v
    return tags


class AlphaAudioPackTest(unittest.TestCase):
    def test_ogg_vorbis_headers_metadata_and_durations(self):
        for filename, spec in EXPECTED_TONES.items():
            path = AUDIO_DIR / filename
            self.assertTrue(path.is_file(), f"Missing audio asset {filename}")
            data = path.read_bytes()
            self.assertGreater(len(data), 4096, f"Audio asset too small: {filename}")
            self.assertLess(len(data), 256 * 1024, f"Audio asset unexpectedly large: {filename}")

            pages = parse_ogg_pages(data)
            self.assertGreaterEqual(len(pages), 3, f"Too few OGG pages in {filename}")
            self.assertTrue(pages[0][0] & 0x02, f"Missing BOS flag on first page of {filename}")
            self.assertTrue(pages[-1][0] & 0x04, f"Missing EOS flag on last page of {filename}")

            ident = pages[0][2]
            self.assertEqual(ident[:7], b"\x01vorbis", f"Missing Vorbis ident header in {filename}")
            vorbis_ver, channels, sample_rate = struct.unpack_from("<IBI", ident, 7)
            self.assertEqual(vorbis_ver, 0)
            self.assertEqual(channels, 2)
            self.assertEqual(sample_rate, 48000)

            tags = parse_vorbis_comments(b"".join(body for _, _, body in pages[1:4]))
            self.assertEqual(tags.get("TITLE"), spec["title"])
            self.assertEqual(tags.get("ARTIST"), "Alpha")
            self.assertEqual(tags.get("ALBUM"), "Alpha OS")
            if spec["loop"]:
                self.assertEqual(tags.get("ANDROID_LOOP"), "true")
            else:
                self.assertNotIn("ANDROID_LOOP", tags)

            last_granule = max(granule for _, granule, _ in pages)
            duration_s = last_granule / float(sample_rate)
            self.assertGreaterEqual(duration_s, spec["min_duration_s"], f"Duration too short: {filename}")
            self.assertLessEqual(duration_s, spec["max_duration_s"], f"Duration too long: {filename}")

    def test_alpha_audio_makefile_and_branding_wiring(self):
        audio_mk_path = BRANDING_DIR / "alpha-audio.mk"
        self.assertTrue(audio_mk_path.is_file())
        audio_mk = audio_mk_path.read_text(encoding="utf-8")
        self.assertIn("alpha_audio_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))", audio_mk)
        self.assertIn("PRODUCT_COPY_FILES +=", audio_mk)
        self.assertIn("PRODUCT_PRODUCT_PROPERTIES +=", audio_mk)
        for filename, spec in EXPECTED_TONES.items():
            expected_copy = (
                f"$(alpha_audio_dir)/audio/{filename}:"
                f"$(TARGET_COPY_OUT_PRODUCT)/media/audio/{spec['subdir']}/{filename}"
            )
            self.assertIn(expected_copy, audio_mk)
            self.assertIn(spec["prop"], audio_mk)

        branding_mk = (BRANDING_DIR / "branding.mk").read_text(encoding="utf-8")
        self.assertIn("$(call inherit-product, $(alpha_branding_dir)/alpha-audio.mk)", branding_mk)


if __name__ == "__main__":
    unittest.main(verbosity=2)
