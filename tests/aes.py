# AES-256-CBC (시험용, 파이썬만으로): 가짜 폰 · 가짜 PC 가 앱과 같은 암호를 쓰게
S = [0] * 256; p = q = 1
while True:
    p ^= (p << 1 & 0xFF) ^ (0x1B if p & 0x80 else 0); q ^= q << 1; q ^= q << 2; q ^= q << 4; q &= 0xFF; q ^= 9 if q & 0x80 else 0
    if q & 0x100: q &= 0xFF
    x = q ^ (q << 1 | q >> 7) & 0xFF ^ (q << 2 | q >> 6) & 0xFF ^ (q << 3 | q >> 5) & 0xFF ^ (q << 4 | q >> 4) & 0xFF; S[p] = x ^ 0x63
    if p == 1: break
S[0] = 0x63; I = [S.index(i) for i in range(256)]; X = lambda a: (a << 1 ^ (0x1B if a & 0x80 else 0)) & 0xFF
def M(a, b):
    r = 0
    while b: r ^= a if b & 1 else 0; a = X(a); b >>= 1
    return r
def keys(k):
    w = [list(k[i:i + 4]) for i in range(0, 32, 4)]; c = 1
    for i in range(8, 60):
        t = list(w[-1])
        if i % 8 == 0: t = [S[b] for b in t[1:] + t[:1]]; t[0] ^= c; c = X(c)
        elif i % 8 == 4: t = [S[b] for b in t]
        w.append([a ^ b for a, b in zip(w[i - 8], t)])
    return [sum(w[i:i + 4], []) for i in range(0, 60, 4)]
def enc(k, b):
    s = [a ^ c for a, c in zip(b, k[0])]
    for r in range(1, 15):
        s = [S[s[(i + 4 * (i % 4)) % 16]] for i in range(16)]
        if r < 14: s = [v for c in range(0, 16, 4) for v in (lambda a: [X(a[j]) ^ X(a[(j + 1) % 4]) ^ a[(j + 1) % 4] ^ a[(j + 2) % 4] ^ a[(j + 3) % 4] for j in range(4)])(s[c:c + 4])]
        s = [a ^ c for a, c in zip(s, k[r])]
    return bytes(s)
def dec(k, b):
    s = [a ^ c for a, c in zip(b, k[14])]
    for r in range(13, -1, -1):
        s = [I[s[(i - 4 * (i % 4)) % 16]] for i in range(16)]; s = [a ^ c for a, c in zip(s, k[r])]
        if r: s = [v for c in range(0, 16, 4) for v in (lambda a: [M(a[j], 14) ^ M(a[(j + 1) % 4], 11) ^ M(a[(j + 2) % 4], 13) ^ M(a[(j + 3) % 4], 9) for j in range(4)])(s[c:c + 4])]
    return bytes(s)
def seal(key, iv, b):
    k = keys(key); n = 16 - len(b) % 16; b += bytes([n]) * n; o = b''; v = iv
    for i in range(0, len(b), 16): v = enc(k, bytes(a ^ c for a, c in zip(b[i:i + 16], v))); o += v
    return o
def open_(key, iv, b):
    k = keys(key); o = b''; v = iv
    for i in range(0, len(b), 16): o += bytes(a ^ c for a, c in zip(dec(k, b[i:i + 16]), v)); v = b[i:i + 16]
    return o[:-o[-1]]
if __name__ == '__main__':   # FIPS-197 C.3
    k = bytes(range(32)); c = enc(keys(k), bytes.fromhex('00112233445566778899aabbccddeeff')); assert c.hex() == '8ea2b7ca516745bfeafc49904b496089'; assert dec(keys(k), c).hex() == '00112233445566778899aabbccddeeff'; print('ok')
