"""Rebuild Dotcha's three short, nonverbal call status sounds (mono PCM16)."""
from math import cos, pi, sin
from pathlib import Path
from struct import pack
import wave

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "app/src/main/res/raw"
RATE = 24_000


def pulse(ms, start, finish, peak, attack, release):
    """A gentle sweep which stays audible on narrow-band call audio."""
    count = ms * RATE // 1000
    samples = []
    for i in range(count):
        t = i / RATE
        x = i / (count - 1)
        phase = 2 * pi * t * (start + (finish - start) * x / 2)
        edge = min(1, x * ms / attack, (1 - x) * ms / release)
        envelope = (1 - cos(pi * edge)) / 2
        body = 0.89 * sin(phase) + 0.085 * sin(2 * phase) + 0.025 * sin(3 * phase)
        samples.append(round(32767 * peak * envelope * body))
    return samples


def ring():
    """One 400 ms telephone ringback burst. The player sets both gaps."""
    count = 400 * RATE // 1000
    samples = []
    for i in range(count):
        t = i / RATE
        # Steady dual frequency, with short rounded edges to avoid clicks
        # and a quiet upper partial for small Bluetooth speakers.
        edge = min(1, t / 0.018, (count - 1 - i) / RATE / 0.036)
        envelope = (1 - cos(pi * edge)) / 2
        body = 0.54 * sin(2 * pi * 400 * t) + 0.42 * sin(2 * pi * 450 * t) + 0.04 * sin(2 * pi * 800 * t)
        samples.append(round(32767 * 0.36 * envelope * body))
    return samples


def write(name, samples, folder=OUTPUT):
    with wave.open(str(folder / (name + ".wav")), "wb") as stream:
        stream.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        stream.writeframes(pack(f"<{len(samples)}h", *samples))


def silence(ms):
    return [0] * (RATE * ms // 1000)


if __name__ == "__main__":
    burst = ring()
    connected = pulse(77, 611, 685, 0.37, 8, 34) + silence(14) + pulse(139, 869, 920, 0.40, 8, 97)
    ended = pulse(72, 740, 667, 0.39, 8, 32) + silence(14) + pulse(118, 510, 435, 0.43, 8, 78)
    write("call_ring", burst)
    write("call_connected", connected)
    write("call_ended", ended)
    # The documentation example mirrors CallSounds.ringStep. Only the three
    # individual samples above ship in the app as call status effects.
    pair = burst + silence(200) + burst
    preview = (pair + silence(1800)) * 2 + pair
    write("call-sounds", preview + silence(750) + connected + silence(1100) + ended + silence(200), ROOT / "docs")
