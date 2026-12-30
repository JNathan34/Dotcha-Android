"""Rebuild Dotcha's three short, nonverbal call status sounds (mono PCM16)."""
from math import cos, pi, sin
from pathlib import Path
from struct import pack
import wave

OUTPUT = Path(__file__).resolve().parents[1] / "app/src/main/res/raw"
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


def write(name, samples):
    with wave.open(str(OUTPUT / (name + ".wav")), "wb") as stream:
        stream.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        stream.writeframes(pack(f"<{len(samples)}h", *samples))


if __name__ == "__main__":
    # Silence between connecting pulses is scheduled by the call state machine.
    write("call_pulse", pulse(184, 512, 566, 0.245, 32, 108))
    gap = [0] * (RATE * 14 // 1000)
    write("call_connected", pulse(77, 611, 685, 0.37, 8, 34) + gap +
          pulse(139, 869, 920, 0.40, 8, 97))
    write("call_ended", pulse(72, 740, 667, 0.39, 8, 32) + gap +
          pulse(118, 510, 435, 0.43, 8, 78))
