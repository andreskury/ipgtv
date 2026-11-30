#!/usr/bin/env python3
"""Build the ipgtv data bundle.

Steps:
  1. Download the iptv-org API (channels, feeds, streams, logos, guides, blocklist).
  2. Merge everything into one compact channels.json for the TV app.
  3. Health-check every stream (HTTP + manifest sanity) and keep a short history.
  4. Write an EPG channels file for the iptv-org/epg grabber.

Standard library only so it runs anywhere (GitHub Actions, laptop).

Usage:
  python3 pipeline/build.py --out public [--previous-url URL] [--skip-health] [--limit N]
"""
from __future__ import annotations

import argparse
import concurrent.futures as cf
import gzip
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from xml.sax.saxutils import escape, quoteattr

API = "https://iptv-org.github.io/api/"
DEFAULT_UA = "VLC/3.0.21 LibVLC/3.0.21"
HERE = os.path.dirname(os.path.abspath(__file__))


def log(*a):
    print(*a, file=sys.stderr, flush=True)


def fetch_json(url: str, timeout: int = 60):
    req = urllib.request.Request(url, headers={"User-Agent": "ipgtv-pipeline", "Accept-Encoding": "gzip"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        data = r.read()
        if r.headers.get("Content-Encoding") == "gzip":
            data = gzip.decompress(data)
    return json.loads(data)


def load_api():
    names = ["channels", "feeds", "streams", "logos", "guides", "blocklist", "categories", "countries"]
    out = {}
    with cf.ThreadPoolExecutor(len(names)) as ex:
        futs = {ex.submit(fetch_json, API + n + ".json"): n for n in names}
        for f in cf.as_completed(futs):
            out[futs[f]] = f.result()
            log(f"api {futs[f]}: {len(out[futs[f]])}")
    return out


# --------------------------------------------------------------------------- merge

def slug(s: str) -> str:
    return re.sub(r"[^a-z0-9]+", "", s.lower())


QUALITY_RE = re.compile(r"\s*\((\d{3,4}p|\d+k)\)\s*|\s*\[[^\]]*\]\s*")


def clean_title(t: str) -> str:
    return QUALITY_RE.sub(" ", t).strip()


def pick_logo(logos_for_channel: list[dict], feed: str | None) -> str | None:
    if not logos_for_channel:
        return None

    def score(l):
        s = 0
        if l.get("in_use"):
            s += 100
        if feed and l.get("feed") == feed:
            s += 50
        if l.get("feed") is None:
            s += 20
        fmt = (l.get("format") or "").upper()
        if fmt in ("PNG", "WEBP", "JPEG"):
            s += 10
        if fmt == "SVG":
            s -= 30  # Android image loaders need extra decoders for SVG
        w, h = l.get("width") or 0, l.get("height") or 0
        if h and 0.8 <= w / h <= 2.5:
            s += 5
        return s

    return max(logos_for_channel, key=score)["url"]


def merge(api: dict) -> list[dict]:
    channels = {c["id"]: c for c in api["channels"]}
    blocked = {b["channel"] for b in api["blocklist"]}
    feeds: dict[str, list] = {}
    for f in api["feeds"]:
        feeds.setdefault(f["channel"], []).append(f)
    logos: dict[str, list] = {}
    for l in api["logos"]:
        logos.setdefault(l["channel"], []).append(l)
    has_guide = {g["channel"] for g in api["guides"] if g.get("channel")}
    feed_langs = {(f["channel"], f["id"]): f.get("languages", []) for f in api["feeds"]}

    out: dict[str, dict] = {}
    for s in api["streams"]:
        cid = s.get("channel")
        if cid and cid in blocked:
            continue
        ch = channels.get(cid) if cid else None
        if ch and ch.get("closed"):
            continue
        if ch:
            key = cid
        else:
            key = "x:" + slug(clean_title(s["title"]))[:60]
            if key == "x:":
                continue
        entry = out.get(key)
        if entry is None:
            if ch:
                chfeeds = feeds.get(cid, [])
                langs = sorted({lang for f in chfeeds for lang in f.get("languages", [])})
                entry = {
                    "id": cid,
                    "name": ch["name"],
                    "country": ch.get("country"),
                    "cats": ch.get("categories", []),
                    "langs": langs,
                    "logo": pick_logo(logos.get(cid, []), s.get("feed")),
                    "nsfw": bool(ch.get("is_nsfw")),
                    "epg": cid in has_guide,
                    "streams": [],
                }
            else:
                entry = {
                    "id": key,
                    "name": clean_title(s["title"]),
                    "country": None,
                    "cats": [],
                    "langs": [],
                    "logo": None,
                    "nsfw": False,
                    "epg": False,
                    "streams": [],
                }
            out[key] = entry
        if any(x["url"] == s["url"] for x in entry["streams"]):
            continue
        langs = feed_langs.get((cid, s.get("feed")), []) if cid else []
        if not langs and cid:
            langs = entry["langs"]
        entry["streams"].append({
            "url": s["url"],
            "title": s.get("title"),
            "langs": langs,
            "feed": s.get("feed"),
            "ref": s.get("referrer"),
            "ua": s.get("user_agent"),
            "q": s.get("quality"),
            "labels": s.get("labels") or [],
        })
    return list(out.values())


# --------------------------------------------------------------------------- health

def _get(url: str, headers: dict, timeout: int, limit: int = 65536):
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        ctype = r.headers.get("Content-Type", "")
        body = r.read(limit)
        return r.status, ctype, body, r.geturl()


def classify_body(ctype: str, body: bytes) -> str | None:
    head = body[:2048].lstrip()
    if head.startswith(b"#EXTM3U"):
        return "hls"
    if b"<MPD" in head[:1024]:
        return "dash"
    if body[:1] == b"\x47" and len(body) > 376 and body[188:189] == b"\x47":
        return "ts"
    if ctype.startswith(("video/", "audio/")) and "mpegurl" not in ctype.lower():
        return "media"
    return None


RES_RE = re.compile(r"RESOLUTION=(\d+)x(\d+)")


def check_stream(stream: dict, timeout: int, follow_variant: bool) -> tuple[str, int | None]:
    """Returns (status, best advertised video height or None)."""
    headers = {"User-Agent": stream.get("ua") or DEFAULT_UA, "Accept": "*/*"}
    if stream.get("ref"):
        headers["Referer"] = stream["ref"]
    url = stream["url"]
    if not url.startswith(("http://", "https://")):
        return "unchecked", None
    height = None
    try:
        status, ctype, body, final = _get(url, headers, timeout)
        kind = classify_body(ctype, body)
        if kind is None:
            return "error", None
        if kind == "hls":
            heights = [int(h) for _, h in RES_RE.findall(body.decode("utf-8", "replace"))]
            height = max(heights) if heights else None
        if kind == "hls" and follow_variant:
            text = body.decode("utf-8", "replace")
            if "#EXT-X-STREAM-INF" in text:
                lines = text.splitlines()
                for i, line in enumerate(lines):
                    if line.startswith("#EXT-X-STREAM-INF"):
                        nxt = next((x.strip() for x in lines[i + 1:] if x.strip() and not x.startswith("#")), None)
                        if not nxt:
                            return "error", height
                        vurl = urllib.parse.urljoin(final, nxt)
                        _, vct, vbody, _ = _get(vurl, headers, timeout, 32768)
                        if classify_body(vct, vbody) != "hls":
                            return "error", height
                        break
            elif "#EXTINF" not in text and "#EXT-X-TARGETDURATION" not in text:
                return "error", height
        return "ok", height
    except urllib.error.HTTPError as e:
        if e.code in (401, 403, 451):
            return "blocked", None
        return "error", None
    except (TimeoutError, OSError) as e:
        if "timed out" in str(e).lower():
            return "timeout", None
        return "error", None
    except Exception:
        return "error", None


def run_health(channels: list[dict], prev: dict, cfg: dict, limit: int | None) -> dict:
    streams = [s for c in channels for s in c["streams"]]
    if limit:
        streams = streams[:limit]
    now = int(time.time())
    health = {}
    done = 0
    t0 = time.time()
    with cf.ThreadPoolExecutor(cfg["workers"]) as ex:
        futs = {ex.submit(check_stream, s, cfg["timeoutSeconds"], cfg["followVariant"]): s for s in streams}
        for f in cf.as_completed(futs):
            s = futs[f]
            st, height = f.result()
            p = prev.get(s["url"], {})
            last_ok = now if st == "ok" else p.get("lastOk")
            fails = 0 if st == "ok" else (p.get("fails", 0) + 1)
            health[s["url"]] = {"st": st, "lastOk": last_ok, "fails": fails, "t": now, "h": height or p.get("h")}
            done += 1
            if done % 1000 == 0:
                log(f"health {done}/{len(streams)} ({time.time() - t0:.0f}s)")
    return health


# --------------------------------------------------------------------------- epg

def write_epg_channels(api: dict, channels: list[dict], cfg: dict, path: str) -> int:
    wanted_countries = set(cfg.get("countries", []))
    extra = set(cfg.get("extraChannels", []))
    prefer = cfg.get("preferLangs", [])
    by_id = {c["id"]: c for c in channels}

    def healthy(c):
        return any(s.get("st") in ("ok", "blocked", "unchecked", None) for s in c["streams"])

    selected = []
    for c in channels:
        if c["id"] in extra or (c.get("country") in wanted_countries and c.get("epg")):
            if cfg.get("onlyHealthy", True) and c["id"] not in extra and not healthy(c):
                continue
            selected.append(c["id"])
    # Home-country channels first, then by stream health, capped.
    order = {cc: i for i, cc in enumerate(cfg.get("countries", []))}
    selected.sort(key=lambda cid: (cid not in extra, order.get(by_id[cid].get("country"), 99), cid))
    selected = selected[: cfg.get("maxChannels", 900)]
    sel = set(selected)

    guides: dict[str, list] = {}
    for g in api["guides"]:
        if g.get("channel") in sel:
            guides.setdefault(g["channel"], []).append(g)

    lines = ['<?xml version="1.0" encoding="UTF-8"?>', "<channels>"]
    n = 0
    for cid in selected:
        opts = guides.get(cid)
        if not opts:
            continue
        stream_feeds = {s.get("feed") for s in by_id[cid]["streams"]}

        def score(g):
            s = 0
            if g.get("lang") in prefer:
                s += 10 * (len(prefer) - prefer.index(g["lang"]))
            if g.get("feed") in stream_feeds:
                s += 5
            return s

        g = max(opts, key=score)
        xmltv_id = cid + ("@" + g["feed"] if g.get("feed") else "")
        lines.append(
            f'  <channel site={quoteattr(g["site"])} lang={quoteattr(g["lang"] or "en")} '
            f'xmltv_id={quoteattr(xmltv_id)} site_id={quoteattr(g["site_id"])}>'
            f'{escape(g.get("site_name") or by_id[cid]["name"])}</channel>'
        )
        n += 1
    lines.append("</channels>")
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    return n


# --------------------------------------------------------------------------- main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="public")
    ap.add_argument("--previous-url", default=None, help="Base URL of the last published bundle (for health history)")
    ap.add_argument("--skip-health", action="store_true")
    ap.add_argument("--limit", type=int, default=None, help="Only health-check the first N streams (testing)")
    ap.add_argument("--config", default=os.path.join(HERE, "config.json"))
    args = ap.parse_args()

    with open(args.config) as f:
        cfg = json.load(f)
    os.makedirs(args.out, exist_ok=True)

    api = load_api()
    channels = merge(api)
    log(f"merged channels: {len(channels)}, streams: {sum(len(c['streams']) for c in channels)}")

    prev = {}
    if args.previous_url:
        try:
            prev = fetch_json(args.previous_url.rstrip("/") + "/health.json")
            log(f"previous health entries: {len(prev)}")
        except Exception as e:
            log(f"no previous health ({e})")

    if args.skip_health:
        health = prev
    else:
        health = run_health(channels, prev, cfg["health"], args.limit)

    for c in channels:
        for s in c["streams"]:
            h = health.get(s["url"])
            s["st"] = h["st"] if h else "unchecked"
            s["lastOk"] = h.get("lastOk") if h else None
            s["fails"] = h.get("fails", 0) if h else 0
            s["h"] = h.get("h") if h else None
        rank = {"ok": 0, "unchecked": 1, "blocked": 2, "timeout": 3, "error": 4}
        c["streams"].sort(key=lambda s: (rank.get(s["st"], 5), -(s["lastOk"] or 0)))

    epg_n = write_epg_channels(api, channels, cfg["epg"], os.path.join(args.out, "epg.channels.xml"))
    log(f"epg channels: {epg_n}")

    cats = {c["id"]: c["name"] for c in api["categories"]}
    countries = {c["code"]: {"name": c["name"], "flag": c.get("flag")} for c in api["countries"]}
    generated = int(time.time())
    bundle = {"v": 1, "generatedAt": generated, "categories": cats, "countries": countries, "channels": channels}

    with open(os.path.join(args.out, "channels.json"), "w", encoding="utf-8") as f:
        json.dump(bundle, f, ensure_ascii=False, separators=(",", ":"))
    with open(os.path.join(args.out, "health.json"), "w", encoding="utf-8") as f:
        json.dump(health, f, separators=(",", ":"))

    stats: dict[str, int] = {}
    for c in channels:
        for s in c["streams"]:
            stats[s["st"]] = stats.get(s["st"], 0) + 1
    meta = {"generatedAt": generated, "channels": len(channels), "streams": stats, "epgChannels": epg_n}
    with open(os.path.join(args.out, "meta.json"), "w") as f:
        json.dump(meta, f, indent=2)
    log(json.dumps(meta))


if __name__ == "__main__":
    main()
