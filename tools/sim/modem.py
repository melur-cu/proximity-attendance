"""Reference model of the Phase 0 ultrasound modem.

Frame = sync tone (150 ms) + 20 data symbols (50 ms each, 4-FSK, 2 bits/symbol)
        carrying 32-bit payload + CRC-8, then a 100 ms gap.
The Kotlin port in core/ must match this exactly (same constants, same CRC).
"""
import numpy as np

SR = 48000
SYNC_F = 19500.0
DATA_F = [18000.0, 18375.0, 18750.0, 19125.0]
SYNC_MS, SYM_MS, GAP_MS, RAMP_MS = 150, 50, 100, 4
BLOCK = SR // 100            # 10 ms analysis blocks
N_SYM = 20                   # 40 bits / 2


def crc8(data: bytes) -> int:
    """CRC-8/ATM: poly 0x07, init 0x00."""
    c = 0
    for b in data:
        c ^= b
        for _ in range(8):
            c = ((c << 1) ^ 0x07) & 0xFF if c & 0x80 else (c << 1) & 0xFF
    return c


def tone(f, ms, amp=0.8):
    n = int(SR * ms / 1000)
    t = np.arange(n) / SR
    x = amp * np.sin(2 * np.pi * f * t)
    r = int(SR * RAMP_MS / 1000)
    ramp = 0.5 - 0.5 * np.cos(np.pi * np.arange(r) / r)
    x[:r] *= ramp
    x[-r:] *= ramp[::-1]
    return x


def encode(payload: int) -> np.ndarray:
    data = payload.to_bytes(4, "big")
    bits = int.from_bytes(data + bytes([crc8(data)]), "big")  # 40 bits
    parts = [tone(SYNC_F, SYNC_MS)]
    for i in range(N_SYM):
        sym = (bits >> (38 - 2 * i)) & 0b11
        parts.append(tone(DATA_F[sym], SYM_MS))
    parts.append(np.zeros(int(SR * GAP_MS / 1000)))
    return np.concatenate(parts)


def goertzel(x, f):
    # Same value as the Goertzel recursion used in Kotlin, computed as a DFT bin.
    n = len(x)
    z = np.dot(x, np.exp(-2j * np.pi * f * np.arange(n) / SR))
    return (z.real ** 2 + z.imag ** 2) / (n * n)


class Decoder:
    """Streaming decoder. feed() returns list of decoded payloads."""

    def __init__(self):
        self.buf = np.zeros(0)
        self.base = 0          # absolute index of buf[0]
        self.pos = 0           # absolute index of next block to analyse
        self.run = 0
        self.sync_sum = 0.0
        self.sync_end = None

    def feed(self, x):
        self.buf = np.concatenate([self.buf, x])
        out = []
        while True:
            if self.sync_end is not None:
                need = self.sync_end + N_SYM * SR * SYM_MS // 1000
                if self.base + len(self.buf) < need:
                    break
                p = self._decode_frame(self.sync_end)
                if p is not None:
                    out.append(p)
                self.pos = need
                self.sync_end = None
                self.run = 0
                continue
            if self.pos + BLOCK > self.base + len(self.buf):
                break
            blk = self.buf[self.pos - self.base:self.pos - self.base + BLOCK]
            ps = goertzel(blk, SYNC_F)
            pd = max(goertzel(blk, f) for f in DATA_F)
            if self.run >= 8:
                avg = self.sync_sum / self.run
                if ps < 0.5 * avg:          # sync tone ended inside this block
                    frac = min(1.0, np.sqrt(ps / avg))
                    self.sync_end = self.pos + int(frac * BLOCK)
                    self.pos += BLOCK
                    continue
            if ps > 4 * pd and ps > 1e-9:
                self.run += 1
                self.sync_sum += ps
            else:
                self.run = 0
                self.sync_sum = 0.0
            self.pos += BLOCK
        drop = self.pos - self.base - 2 * SR   # keep 2 s of history
        if drop > 0:
            self.buf = self.buf[drop:]
            self.base += drop
        return out

    def _decode_frame(self, start):
        s = SR * SYM_MS // 1000
        g = SR * 10 // 1000
        bits = 0
        for i in range(N_SYM):
            a = start + i * s + g - self.base
            seg = self.buf[a:a + s - 2 * g]
            pw = [goertzel(seg, f) for f in DATA_F]
            bits = (bits << 2) | int(np.argmax(pw))
        raw = bits.to_bytes(5, "big")
        if crc8(raw[:4]) != raw[4]:
            return None
        return int.from_bytes(raw[:4], "big")
