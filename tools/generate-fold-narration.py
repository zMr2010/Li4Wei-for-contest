#!/usr/bin/env python3
"""Rebuild a puzzle voice bank offline from the recorded settings in its manifest.

Check with Python 3, ffmpeg and ffprobe: python3 tools/generate-fold-narration.py --check
Add --bank stone_voice for the third chapter.
To regenerate, use --generate with mlx-audio 0.6.10, numpy, scipy, pyloudnorm and
the cached guidance model on Apple Silicon. Use --output DIR for a preview.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
BANK = ASSETS / "fold_voice"
REF_TEXT = "看，走到这里就被挡住了。墙上没有门，小人也不能穿过去。我们先停下来，试着换一个方向。"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def measure(path):
    stream, = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_streams", "-of", "json", str(path)]))["streams"]
    if (stream["codec_name"], stream["profile"], stream["sample_rate"], stream["channels"]) != ("aac", "LC", "48000", 2):
        raise ValueError(f"Expected 48 kHz stereo AAC-LC in {path}")
    log = subprocess.run(["ffmpeg", "-hide_banner", "-xerror", "-i", str(path), "-af", "volumedetect",
                          "-f", "null", "-"], check=True, capture_output=True, text=True).stderr
    rms, peak = map(float, re.findall(r"(?:mean|max)_volume: ([-.0-9]+) dB", log))
    duration = float(stream["duration"])
    limit = 3.6 if path.stem == "fold_done" else 6.0
    if path.stem.startswith("stone_") and path.stem.endswith("_clue"):
        limit = 9.0   # player-requested captions last nine seconds
    if not (.5 <= duration < limit and -21 <= rms <= -18 and peak <= -1.):
        raise ValueError(f"Check {path.name}: {duration}s, {rms} dB RMS, peak {peak} dB")
    return {"durationSeconds": duration, "sha256": sha(path.read_bytes())}, rms, peak


def generate(bank, output, folder="fold_voice"):
    os.environ.update(HF_HUB_OFFLINE="1", TRANSFORMERS_OFFLINE="1")
    import mlx.core as mx
    from mlx_audio.tts.utils import load_model
    from huggingface_hub import snapshot_download
    import numpy as np
    import soundfile as sf
    from master_narration import master_clip, VOICE_TARGET
    bank["voiceTargetLufs"] = VOICE_TARGET[folder]
    model = load_model(snapshot_download(bank["model"], local_files_only=True))
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as directory:
        ref = Path(directory) / "reference.wav"
        subprocess.run(["ffmpeg", "-v", "error", "-i", str(ROOT / bank["reference"]["file"]),
                        "-ar", "24000", "-ac", "1", str(ref)], check=True)
        for clip in bank["clips"]:
            mx.random.seed(clip["seed"])
            parts = model.generate(text=clip["spokenText"], ref_audio=str(ref), ref_text=REF_TEXT,
                                   lang_code="chinese", temperature=clip["temperature"], max_tokens=530)
            samples = np.concatenate([np.array(p.audio) for p in parts]).ravel()
            # Use the original PCM once. No lossy intermediate or speed change.
            if not np.isfinite(samples).all() or np.max(np.abs(samples)) < .04:
                raise ValueError(f"Silent or invalid take: {clip['id']}")
            rate = model.sample_rate
            start, end = np.flatnonzero(np.abs(samples) > .009)[[0, -1]]
            take = Path(directory) / "take.wav"
            sf.write(take, samples[max(0, start - int(.085 * rate)):end + int(.15 * rate)], rate, subtype="PCM_16")
            master_clip(take, output / clip["file"], folder)


def verify(bank, output, update=False):
    levels = []
    for clip in bank["clips"]:
        info, rms, peak = measure(output / clip["file"])
        info["textSha256"] = sha(clip["text"].encode())
        if update:
            clip.update(info)
        elif any(clip.get(k) != v for k, v in info.items()):
            raise ValueError(f"Manifest mismatch for {clip['id']}")
        levels.append((info["durationSeconds"], rms, peak))
    if {p.name for p in output.glob("*.m4a")} != {c["file"] for c in bank["clips"]}:
        raise ValueError("Unreferenced audio file in puzzle voice bank")
    if update:
        (output / "manifest.json").write_text(json.dumps(bank, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    duration, rms, peak = zip(*levels)
    print(f"{len(levels)} clips, {sum(duration):.2f}s ({min(duration):.2f}–{max(duration):.2f}s), "
          f"RMS {min(rms)}–{max(rms)} dB, max peak {max(peak)} dB")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true")
    mode.add_argument("--generate", action="store_true")
    parser.add_argument("--bank", choices=("fold_voice", "stone_voice"), default="fold_voice")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    source = ASSETS / args.bank
    args.output = args.output or source
    bank = json.loads(((source if args.generate else args.output) / "manifest.json").read_text(encoding="utf-8"))
    original = json.loads((ASSETS / "guidance/manifest.json").read_text(encoding="utf-8"))
    if any(bank[key] != original[key] for key in ("engine", "model", "reference", "encoding")):
        raise ValueError("The puzzle and guidance voice configurations differ")
    if sha((ROOT / bank["reference"]["file"]).read_bytes()) != bank["reference"]["sha256"]:
        raise ValueError("Reference audio changed")
    ids = set()
    for clip in bank["clips"]:
        key = clip["id"]
        if key in ids or not re.fullmatch(args.bank.split("_")[0] + "_[a-z_0-9]+", key) or clip["file"] != key + ".m4a":
            raise ValueError(f"Invalid voice id or filename: {key}")
        spoken = clip["text"].replace("270°", "二百七十度").replace("180°", "一百八十度").replace("90°", "九十度").replace("0°", "零度").replace("AB", "A、B").replace("BC", "B、C")
        if re.sub("[「」 ]", "", spoken) != clip["spokenText"].replace(" ", ""):
            raise ValueError(f"Caption and spoken text differ for {key}")
        ids.add(key)
    if args.generate:
        # An interrupted generation should leave the existing APK assets intact.
        with tempfile.TemporaryDirectory() as directory:
            staging = Path(directory)
            generate(bank, staging, args.bank)
            verify(bank, staging, update=True)
            shutil.copytree(staging, args.output, dirs_exist_ok=True)
    else:
        verify(bank, args.output)


if __name__ == "__main__":
    main()
