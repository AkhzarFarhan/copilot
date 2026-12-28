#!/usr/bin/env python3
"""Makes the built-in voice again: app/src/main/assets/voice/<key>.ogg, one file per sentence.

The sentences and their file names come from core/VoiceLines.kt. The voice is Kokoro-82M v1.0
(Apache License 2.0), an even blend of its voices hm_psi and am_fenrir. The app doesn't contain the
model, only the finished sounds.

    pip install kokoro-onnx soundfile numpy        # and ffmpeg
    python3 make_voice.py kokoro-v1.0.onnx voices.npz

Both files come with the kokoro-onnx project. voices.npz holds one array per voice.
"""
import pathlib
import re
import subprocess
import sys
import tempfile

import numpy as np
import soundfile as sf
from kokoro_onnx import Kokoro

APP = pathlib.Path(__file__).resolve().parent.parent / "app/src/main"
BLEND = {"hm_psi": 0.5, "am_fenrir": 0.5}
SPEED = 0.95
LOUDNESS_DB = -17.0
TRIM = ("silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.03,areverse,"
        "silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.08,areverse")


def lines():
    kt = (APP / "java/com/copilot/amaze/core/VoiceLines.kt").read_text(encoding="utf-8")
    names = dict(re.findall(r'const val (\w+) = "(\w+)"', kt))
    for key, text in re.findall(r'Line\(("?\w+"?), "\w*", "([^"]+)"\)', kt):
        yield (key.strip('"') if key.startswith('"') else names[key]), text


def main(model, voices):
    kokoro = Kokoro(model, voices)
    table = np.load(voices)
    voice = sum(table[n] * w for n, w in BLEND.items())
    out = APP / "assets/voice"
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        wav = str(pathlib.Path(tmp) / "a.wav")
        for key, text in lines():
            sound, rate = kokoro.create(text if text[-1] in ".!" else text + ".", voice=voice, speed=SPEED, lang="en-us")
            sf.write(wav, sound, rate)
            probe = subprocess.run(["ffmpeg", "-hide_banner", "-i", wav, "-af", TRIM + ",volumedetect", "-f", "null", "-"],
                                   capture_output=True, text=True).stderr
            gain = LOUDNESS_DB - float(re.search(r"mean_volume: (\S+) dB", probe).group(1))
            subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", wav, "-af",
                            f"{TRIM},highpass=f=90,volume={gain:.2f}dB,alimiter=limit=0.89:level=false,afade=t=in:d=0.01",
                            "-ar", "24000", "-ac", "1", "-map_metadata", "-1", "-fflags", "+bitexact", "-flags:a", "+bitexact",
                            "-c:a", "libvorbis", "-q:a", "4", str(out / f"{key}.ogg")], check=True)
            print(key)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(*sys.argv[1:])
