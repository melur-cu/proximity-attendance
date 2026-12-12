"""Stress test of the reference modem: noise, delay, clock drift, echo, roll-off."""
import numpy as np
from scipy.signal import resample_poly, butter, lfilter
from modem import SR, encode, Decoder, crc8

rng = np.random.default_rng(1)


def channel(x, snr_db, drift_ppm, echo, rolloff):
    if drift_ppm:
        up = 1_000_000 + drift_ppm
        x = resample_poly(x, up // 10, 100_000)
    if echo:
        d = int(SR * 0.012)
        y = x.copy()
        y[d:] += 0.5 * x[:-d]
        d2 = int(SR * 0.031)
        y[d2:] += 0.3 * x[:-d2]
        x = y
    if rolloff:
        b, a = butter(2, 19000 / (SR / 2), "low")
        x = lfilter(b, a, x)
    x = x * 0.05
    p = np.mean(x[np.abs(x) > 0] ** 2)
    n = rng.normal(0, np.sqrt(p / 10 ** (snr_db / 10)), len(x))
    # low-frequency "classroom" noise (speech band), much louder than the tone
    t = np.arange(len(x)) / SR
    hum = 0.2 * np.sin(2 * np.pi * 300 * t) + 0.1 * np.sin(2 * np.pi * 2500 * t)
    return x + n + hum


def trial(snr_db, drift_ppm=0, echo=False, rolloff=False, frames=3):
    payloads = [int(rng.integers(0, 2**32)) for _ in range(frames)]
    sig = np.concatenate([np.zeros(int(rng.integers(0, SR)))] + [encode(p) for p in payloads] + [np.zeros(SR // 2)])
    rx = channel(sig, snr_db, drift_ppm, echo, rolloff)
    dec = Decoder()
    got = []
    for i in range(0, len(rx), 1024):           # feed in AudioRecord-sized chunks
        got += dec.feed(rx[i:i + 1024])
    return sum(1 for p in payloads if p in got), len(got) - sum(1 for g in got if g in payloads)


assert crc8(b"123456789") == 0xF4, "CRC-8/ATM check value"
for cond in [dict(snr_db=20), dict(snr_db=10), dict(snr_db=5), dict(snr_db=0),
             dict(snr_db=10, drift_ppm=200), dict(snr_db=10, echo=True),
             dict(snr_db=10, rolloff=True), dict(snr_db=5, drift_ppm=200, echo=True, rolloff=True)]:
    ok = bad = 0
    for _ in range(8):
        o, b = trial(**cond)
        ok += o
        bad += b
    print(f"{cond}: decoded {ok}/24 frames, false {bad}")
