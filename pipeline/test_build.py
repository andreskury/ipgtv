"""Unit tests for the pure parts of build.py. Run: python3 -m unittest discover pipeline"""
import os
import tempfile
import unittest
from unittest import mock

import build


class SlugAndTitleTest(unittest.TestCase):
    def test_slug(self):
        self.assertEqual(build.slug("Canal 9 (Buenos Aires)"), "canal9buenosaires")
        self.assertEqual(build.slug("  --  "), "")

    def test_clean_title(self):
        self.assertEqual(build.clean_title("Telefe (720p) [Geo-blocked]"), "Telefe")
        self.assertEqual(build.clean_title("A (1080p) B"), "A B")
        self.assertEqual(build.clean_title("Movies [Not 24/7] (4k)"), "Movies")
        self.assertEqual(build.clean_title("Plain"), "Plain")


class PickLogoTest(unittest.TestCase):
    def test_empty(self):
        self.assertIsNone(build.pick_logo([], None))

    def test_prefers_in_use_then_feed_then_raster(self):
        logos = [
            {"url": "svg", "format": "SVG", "in_use": True, "feed": None, "width": 512, "height": 512},
            {"url": "png", "format": "PNG", "in_use": True, "feed": None, "width": 512, "height": 512},
            {"url": "unused", "format": "PNG", "in_use": False, "feed": None},
        ]
        self.assertEqual(build.pick_logo(logos, None), "png")
        logos.append({"url": "feed", "format": "PNG", "in_use": True, "feed": "HD"})
        self.assertEqual(build.pick_logo(logos, "HD"), "feed")

    def test_zero_height_does_not_divide_by_zero(self):
        self.assertEqual(build.pick_logo([{"url": "a", "width": 100, "height": 0}], None), "a")


def api(**over):
    base = {
        "channels": [
            {"id": "Telefe.ar", "name": "Telefe", "country": "AR", "categories": ["general"]},
            {"id": "Closed.ar", "name": "Closed", "closed": "2020-01-01"},
            {"id": "Blocked.ar", "name": "Blocked"},
        ],
        "feeds": [
            {"channel": "Telefe.ar", "id": "SD", "languages": ["spa"]},
            {"channel": "Telefe.ar", "id": "EN", "languages": ["eng"]},
        ],
        "streams": [
            {"channel": "Telefe.ar", "feed": "SD", "url": "http://t/1", "title": "Telefe (720p)", "quality": "720p",
             "referrer": "http://ref", "user_agent": "UA", "labels": ["Geo-blocked"]},
            {"channel": "Telefe.ar", "feed": None, "url": "http://t/2", "title": "Telefe"},
            {"channel": "Telefe.ar", "feed": "SD", "url": "http://t/1", "title": "Telefe dup"},
            {"channel": "Closed.ar", "url": "http://c/1", "title": "Closed"},
            {"channel": "Blocked.ar", "url": "http://b/1", "title": "Blocked"},
            {"channel": None, "url": "http://n/1", "title": "No Id Channel (480p)"},
            {"channel": None, "url": "http://n/2", "title": "No ID channel [Geo-blocked]"},
            {"channel": None, "url": "http://n/3", "title": "(720p)"},
        ],
        "logos": [{"channel": "Telefe.ar", "url": "logo.png", "format": "PNG", "in_use": True}],
        "guides": [{"channel": "Telefe.ar"}, {"channel": None}],
        "blocklist": [{"channel": "Blocked.ar"}],
    }
    base.update(over)
    return base


class MergeTest(unittest.TestCase):
    def setUp(self):
        self.out = {c["id"]: c for c in build.merge(api())}

    def test_skips_closed_blocked_and_untitled(self):
        self.assertEqual(set(self.out), {"Telefe.ar", "x:noidchannel"})

    def test_known_channel(self):
        c = self.out["Telefe.ar"]
        self.assertEqual(c["name"], "Telefe")
        self.assertEqual(c["country"], "AR")
        self.assertEqual(c["cats"], ["general"])
        self.assertEqual(c["langs"], ["eng", "spa"])
        self.assertEqual(c["logo"], "logo.png")
        self.assertTrue(c["epg"])
        self.assertFalse(c["nsfw"])

    def test_streams_deduplicated_with_options(self):
        s = self.out["Telefe.ar"]["streams"]
        self.assertEqual([x["url"] for x in s], ["http://t/1", "http://t/2"])
        self.assertEqual(s[0]["ref"], "http://ref")
        self.assertEqual(s[0]["ua"], "UA")
        self.assertEqual(s[0]["q"], "720p")
        self.assertEqual(s[0]["labels"], ["Geo-blocked"])
        self.assertEqual(s[0]["langs"], ["spa"])
        # No feed: falls back to the channel's languages.
        self.assertEqual(s[1]["langs"], ["eng", "spa"])
        self.assertEqual(s[1]["labels"], [])

    def test_unknown_channels_grouped_by_clean_title(self):
        c = self.out["x:noidchannel"]
        self.assertEqual(c["name"], "No Id Channel")
        self.assertIsNone(c["country"])
        self.assertEqual([x["url"] for x in c["streams"]], ["http://n/1", "http://n/2"])
        self.assertEqual(c["streams"][0]["langs"], [])


class ClassifyBodyTest(unittest.TestCase):
    def test_hls(self):
        self.assertEqual(build.classify_body("text/plain", b"\n  #EXTM3U\n#EXT-X-VERSION:3"), "hls")

    def test_dash(self):
        self.assertEqual(build.classify_body("", b'<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash">'), "dash")

    def test_ts(self):
        body = bytearray(400)
        body[0] = 0x47
        body[188] = 0x47
        self.assertEqual(build.classify_body("application/octet-stream", bytes(body)), "ts")

    def test_media_content_type(self):
        self.assertEqual(build.classify_body("video/mp4", b"\x00\x00"), "media")
        self.assertEqual(build.classify_body("audio/aac", b""), "media")

    def test_mpegurl_without_playlist_is_not_media(self):
        self.assertIsNone(build.classify_body("audio/mpegurl", b"<html>error</html>"))
        self.assertIsNone(build.classify_body("application/vnd.apple.mpegURL", b"<html>"))

    def test_html_error_page(self):
        self.assertIsNone(build.classify_body("text/html", b"<html>404</html>"))


class RunHealthTest(unittest.TestCase):
    def test_history(self):
        channels = [{"streams": [{"url": "ok"}, {"url": "err"}, {"url": "new-err"}]}]
        prev = {
            "ok": {"st": "error", "lastOk": 5, "fails": 4, "h": 480},
            "err": {"st": "ok", "lastOk": 7, "fails": 2, "h": 720},
        }
        results = {"ok": ("ok", 1080), "err": ("error", None), "new-err": ("blocked", None)}
        cfg = {"workers": 2, "timeoutSeconds": 1, "followVariant": False}
        with mock.patch.object(build, "check_stream", side_effect=lambda s, *_: results[s["url"]]), \
                mock.patch.object(build.time, "time", return_value=1000):
            h = build.run_health(channels, prev, cfg, None)
        self.assertEqual(h["ok"], {"st": "ok", "lastOk": 1000, "fails": 0, "t": 1000, "h": 1080})
        self.assertEqual(h["err"], {"st": "error", "lastOk": 7, "fails": 3, "t": 1000, "h": 720})
        self.assertEqual(h["new-err"], {"st": "blocked", "lastOk": None, "fails": 1, "t": 1000, "h": None})

    def test_limit(self):
        channels = [{"streams": [{"url": str(i)} for i in range(5)]}]
        cfg = {"workers": 1, "timeoutSeconds": 1, "followVariant": False}
        with mock.patch.object(build, "check_stream", return_value=("ok", None)):
            self.assertEqual(set(build.run_health(channels, {}, cfg, 2)), {"0", "1"})


class CheckStreamTest(unittest.TestCase):
    def test_non_http_is_unchecked_without_network(self):
        with mock.patch.object(build, "_get") as get:
            self.assertEqual(build.check_stream({"url": "rtmp://x/live"}, 1, True), ("unchecked", None))
            get.assert_not_called()

    def test_master_playlist_height_and_variant(self):
        master = b"#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=1280x720\nlow.m3u8\n#EXT-X-STREAM-INF:RESOLUTION=1920x1080\nhi.m3u8\n"
        calls = []

        def fake_get(url, headers, timeout, limit=65536):
            calls.append((url, headers))
            if url.endswith("master.m3u8"):
                return 200, "application/vnd.apple.mpegurl", master, url
            return 200, "application/vnd.apple.mpegurl", b"#EXTM3U\n#EXTINF:6,\nseg.ts\n", url

        with mock.patch.object(build, "_get", side_effect=fake_get):
            st = build.check_stream({"url": "http://h/live/master.m3u8", "ua": "UA", "ref": "http://r"}, 1, True)
        self.assertEqual(st, ("ok", 1080))
        self.assertEqual(calls[1][0], "http://h/live/low.m3u8")
        self.assertEqual(calls[0][1]["User-Agent"], "UA")
        self.assertEqual(calls[0][1]["Referer"], "http://r")

    def test_http_errors(self):
        import urllib.error

        def raise_code(code):
            def f(*a, **k):
                raise urllib.error.HTTPError("http://x", code, "x", {}, None)
            return f

        for code, want in [(403, "blocked"), (451, "blocked"), (404, "error"), (500, "error")]:
            with mock.patch.object(build, "_get", side_effect=raise_code(code)):
                self.assertEqual(build.check_stream({"url": "http://x"}, 1, False), (want, None), code)
        with mock.patch.object(build, "_get", side_effect=TimeoutError("timed out")):
            self.assertEqual(build.check_stream({"url": "http://x"}, 1, False), ("timeout", None))


class EpgChannelsTest(unittest.TestCase):
    def test_selection_and_guide_choice(self):
        channels = [
            {"id": "A.ar", "name": "A", "country": "AR", "epg": True, "streams": [{"st": "ok", "feed": "SD"}]},
            {"id": "B.ar", "name": "B", "country": "AR", "epg": True, "streams": [{"st": "error"}]},
            {"id": "C.us", "name": "C & Co", "country": "US", "epg": True, "streams": [{"st": "ok"}]},
            {"id": "D.uy", "name": "D", "country": "UY", "epg": True, "streams": [{"st": "timeout"}]},
            {"id": "E.ar", "name": "E", "country": "AR", "epg": False, "streams": [{"st": "ok"}]},
        ]
        api_data = {"guides": [
            {"channel": "A.ar", "site": "s1", "lang": "en", "site_id": "1", "feed": None},
            {"channel": "A.ar", "site": "s2", "lang": "es", "site_id": "2", "feed": "SD", "site_name": "A <HD>"},
            {"channel": "B.ar", "site": "s", "lang": "es", "site_id": "b"},
            {"channel": "C.us", "site": "s", "lang": None, "site_id": "c"},
        ]}
        cfg = {"countries": ["AR"], "extraChannels": ["C.us"], "preferLangs": ["es", "en"]}
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "epg.xml")
            n = build.write_epg_channels(api_data, channels, cfg, path)
            with open(path, encoding="utf-8") as f:
                xml = f.read()
        self.assertEqual(n, 2)
        lines = [l for l in xml.splitlines() if "<channel " in l]
        # Extra channels first, then home country; unhealthy B and no-EPG E dropped; UY not wanted.
        self.assertIn('xmltv_id="C.us"', lines[0])
        self.assertIn('lang="en"', lines[0])
        self.assertIn(">C &amp; Co</channel>", lines[0])
        self.assertIn('site="s2"', lines[1])
        self.assertIn('xmltv_id="A.ar@SD"', lines[1])
        self.assertIn(">A &lt;HD&gt;</channel>", lines[1])


if __name__ == "__main__":
    unittest.main()
