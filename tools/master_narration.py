#!/usr/bin/env python3
"""Offline stereo voice master. Requires numpy, scipy, pyloudnorm, ffmpeg and ffprobe.

python tools/master_narration.py --dry DIR --output PREVIEW
python tools/master_narration.py --check [--output PREVIEW]

DIR has the three original mono M4A banks with manifests and the four mono
opening/{arrival,return,hero_return,hero_victory}.wav takes. Keep it separate from the packaged assets.
The preview contains voice banks only. No music or movie is copied or processed.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

import numpy as np
import pyloudnorm as pyln
from scipy.signal import resample_poly
from scipy.ndimage import maximum_filter1d, uniform_filter1d

from mind_voice import spatialize

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
REFERENCE = "tools/voice-reference/l3_blocked.m4a"
RATE = 48000
BITRATE = 192
ENCODING = dict(codec="AAC-LC", nominalBitrateKbps=BITRATE, channels=2, sampleRateHz=RATE)
FORMAT = f"AAC-LC, stereo, {RATE} Hz, {BITRATE} kbit/s, M4A"
METER = pyln.Meter(RATE)
VOICE_TARGET = {"guidance": -16., "fold_voice": -16., "stone_voice": -16., "narration": -16., "opening": -15.5}
# Guidance and Fold wait for MediaPlayer completion. Keep their existing
# 100–150 ms release plus a short fade. fold_done still fits the 3.6 s recap.
TAIL = {"guidance": .14, "fold_voice": .14, "stone_voice": .14, "narration": .80, "opening": 1.05}
LEAD = {"arrival": .28, "return": .12, "hero_return": .12, "hero_victory": .18}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def filename(clip):
    name = clip["file"] if "file" in clip else clip["id"] + ".m4a"
    if Path(name).name != name or not name.endswith(".m4a"):
        raise ValueError(f"Invalid voice filename: {name}")
    return name


def probe(path):
    stream, = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_streams", "-of", "json", str(path)]))["streams"]
    return stream


def decode(path):
    pcm = subprocess.check_output(["ffmpeg", "-v", "error", "-xerror", "-i", str(path),
                                   "-ar", str(RATE), "-f", "f32le", "-"])
    return np.frombuffer(pcm, "<f4")


def level_voice(y, bank):
    """Raise dialogue at source, leaving headroom for AAC and the instrumental loop."""
    # Apply the same short, smoothed gain envelope to both ears to preserve the image.
    # The 20 ms peak window surrounds the 10 ms ramp, so consonants don't clip.
    for _ in range(2):
        y *= 10 ** ((VOICE_TARGET[bank] - METER.integrated_loudness(y)) / 20)
        peak = maximum_filter1d(np.max(np.abs(y), axis=1), RATE // 50)
        envelope = .74 / np.maximum(peak, .74)
        y *= uniform_filter1d(envelope, RATE // 100)[:, None]
    return y


def master_clip(source, dest, bank):
    if source.resolve() == dest.resolve():
        raise ValueError("Keep the dry take separate from its master")
    if probe(source)["channels"] != 1:
        raise ValueError(f"Expected a dry mono take, refusing to layer effects on {source}")
    x = decode(source)
    if not np.isfinite(x).all() or np.max(np.abs(x)) < .01:
        raise ValueError(f"Invalid or silent take: {source}")
    if bank == "opening":
        x = np.pad(x, (round(RATE * LEAD[dest.stem]), 0))
    x = x * 10 ** ((-20 - METER.integrated_loudness(x)) / 20)
    y = spatialize(x, RATE)[:len(x) + round(RATE * TAIL[bank])]
    fade = np.linspace(1, 0, round(.14 * RATE))
    y[-len(fade):] *= (.5 - .5 * np.cos(np.pi * fade))[:, None]
    if bank == "narration":
        # Preserve the original mastering for the 29 archived, silent-sandbox lessons.
        y *= min(.79 / np.max(np.abs(y)), 10 ** ((-18 - METER.integrated_loudness(y)) / 20))
    else:
        y = level_voice(y, bank)
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", str(RATE), "-ac", "2",
                    "-i", "-", "-c:a", "aac", "-b:a", f"{BITRATE}k", "-movflags", "+faststart",
                    str(dest)], input=y.astype("<f4").tobytes(), check=True)
    return float(probe(dest)["duration"])


def build(dry, output, bank):
    if bank == "opening":
        manifest = {"clips": [{"id": key, "file": f"{key}.m4a"} for key in LEAD]}
    else:
        manifest = json.loads((dry / bank / "manifest.json").read_text())
    if bank == "narration":
        manifest["format"] = FORMAT
    else:
        manifest["encoding"] = ENCODING
    if "reference" in manifest:
        if sha(ROOT / REFERENCE) != manifest["reference"]["sha256"]:
            raise ValueError("Original TTS reference changed")
        manifest["reference"]["file"] = REFERENCE
    manifest["voiceTargetLufs"] = VOICE_TARGET[bank]
    folder = output / bank
    folder.mkdir(parents=True)
    for clip in manifest["clips"]:
        name = filename(clip)
        dest = folder / name
        source = dry / bank / (dest.with_suffix(".wav").name if bank == "opening" else name)
        key = "audioSha256" if bank == "narration" else "sha256"
        if bank != "opening" and sha(source) != clip[key]:
            raise ValueError(f"Source hash mismatch: {source}")
        clip["durationSeconds"] = master_clip(source, dest, bank)
        clip[key] = sha(dest)
        if "bytes" in clip:
            clip["bytes"] = dest.stat().st_size
    (folder / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")


def check(folder):
    manifest = json.loads((folder / "manifest.json").read_text())
    if folder.name == "narration":
        if manifest["format"] != FORMAT:
            raise ValueError("Incorrect narration format")
    elif manifest["encoding"] != ENCODING:
        raise ValueError(f"Incorrect encoding in {folder}")
    if folder.name in ("guidance", "fold_voice", "stone_voice"):
        if manifest["reference"] != {"file": REFERENCE, "sha256": sha(ROOT / REFERENCE)}:
            raise ValueError("Original TTS reference changed")
    target = manifest.get("voiceTargetLufs")
    if target is not None and target != VOICE_TARGET[folder.name]:
        raise ValueError(f"Incorrect voice target in {folder}")
    levels = []
    names = set()
    for clip in manifest["clips"]:
        name = filename(clip)
        names.add(name)
        path = folder / name
        if "text" in clip and hashlib.sha256(clip["text"].encode()).hexdigest() != clip["textSha256"]:
            raise ValueError(f"Caption mismatch: {path}")
        stream = probe(path)
        if (stream["codec_name"], stream["profile"], stream["sample_rate"], stream["channels"]) != (
                "aac", "LC", str(RATE), 2):
            raise ValueError(f"Expected stereo AAC-LC at {RATE} Hz: {path}")
        duration = float(stream["duration"])
        if (sha(path) != clip.get("sha256", clip.get("audioSha256")) or duration != clip["durationSeconds"]
                or clip.get("bytes", path.stat().st_size) != path.stat().st_size):
            raise ValueError(f"Manifest mismatch: {path}")
        y = decode(path).reshape(-1, 2)
        lufs = METER.integrated_loudness(y)
        peak = 20 * np.log10(np.max(np.abs(resample_poly(y, 4, 1, axis=0))))
        corr = np.corrcoef(y.T)[0, 1]
        # Keep the original limits for archived takes. New masters have a tighter loudness range.
        archived = folder.name == "narration"
        level_ok = -21 < lufs < -16 if archived or target is None else abs(lufs - target) <= .6
        if not (level_ok and peak <= -1 and .4 < corr < .98):
            raise ValueError(f"{path}: {lufs:.2f} LUFS, {peak:.2f} dBTP, L/R correlation {corr:.3f}")
        levels.append((duration, lufs, peak, corr))
    if len(names) != len(levels) or names != {p.name for p in folder.glob("*.m4a")}:
        raise ValueError(f"Duplicate or unreferenced tracks in {folder}")
    duration, lufs, peak, corr = zip(*levels)
    print(f"{folder.name}: {len(levels)} clips, {sum(duration):.2f}s, {min(lufs):.2f} to {max(lufs):.2f} LUFS, "
          f"max {max(peak):.2f} dBTP, L/R correlation {min(corr):.3f} to {max(corr):.3f}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--dry", type=Path)
    mode.add_argument("--check", action="store_true")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.dry and not args.output:
        parser.error("Set --output to a fresh preview location")
    for pack in TAIL:
        # The original master session predates the separately produced stone prompts.
        if pack == "stone_voice" and args.dry and not (args.dry / pack).exists():
            continue
        if args.dry:
            build(args.dry, args.output, pack)
        check((args.output or ASSETS) / pack)
