package com.xiaoli.xhzx.classcaller.core;

import java.nio.charset.StandardCharsets;

/** 从 edge-tts 7.4.2 的 drm.py 移植：魔改 SHA-256 + CS64，生成 Sec-MS-GEC v2 */
public final class EdgeGec {

    // ===== 常量（与 drm.py 完全一致）=====
    private static final int[] SHA256_INITIAL = {
            0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A,
            0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19};
    private static final int[] SHA256_STATE = {
            0xFD9FBEA2, 0x91243CE7, 0xBE499094, 0xCD2E1E0A,
            0x6C006F49, 0x04BD35AB, 0xFEB0A7E4, 0x03EFFBD2};
    private static final int[] SHA256_SCHEDULE = {
            0xEB24BF9E, 0x1558691F, 0xA0C09EE2, 0x0CFA32BA,
            0xA622EE8C, 0xD1DD9491, 0xC0DD25A0, 0xF9E70AB6,
            0xF0C31573, 0x7058CE4E, 0x7188E606, 0x00E5AB33,
            0xD258B060, 0x72766564};
    private static final int SHA256_ADJUSTMENT = 0xC9DC06A7;
    private static final int SHA256_SIGMA0_ADJUSTMENT = 0x059C0B80;
    private static final int SHA256_SIGMA1_ADJUSTMENT = 0x000B92C0;
    private static final int CS64_FACTOR = 0x82893933;
    private static final int CS64_ADJUSTMENT0 = 0xF2F90B1A;
    private static final int CS64_ADJUSTMENT1 = 0x0B1A0000;
    private static final int[] SHA256_ROUND_CONSTANTS = {
            0x428A2F98, 0x71374491, 0xB5C0FBCF, 0xE9B5DBA5, 0x3956C25B, 0x59F111F1, 0x923F82A4, 0xAB1C5ED5,
            0xD807AA98, 0x12835B01, 0x243185BE, 0x550C7DC3, 0x72BE5D74, 0x80DEB1FE, 0x9BDC06A7, 0xC19BF174,
            0xE49B69C1, 0xEFBE4786, 0x0FC19DC6, 0x240CA1CC, 0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
            0x983E5152, 0xA831C66D, 0xB00327C8, 0xBF597FC7, 0xC6E00BF3, 0xD5A79147, 0x06CA6351, 0x14292967,
            0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13, 0x650A7354, 0x766A0ABB, 0x81C2C92E, 0x92722C85,
            0xA2BFE8A1, 0xA81A664B, 0xC24B8B70, 0xC76C51A3, 0xD192E819, 0xD6990624, 0xF40E3585, 0x106AA070,
            0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5, 0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3,
            0x748F82EE, 0x78A5636F, 0x84C87814, 0x8CC70208, 0x90BEFFFA, 0xA4506CEB, 0xBEF9A3F7, 0xC67178F2,
    };
    private static final int[] SHA256_BLOCK_CONSTANTS = {
            0x428A2F98, 0x71374491, 0xB5C0FBCF, 0xE9B5DBA5, 0x3956C25B, 0x59F111F1, 0x923F82A4, 0xAB1C5ED5,
            0xD807AA98, 0x12835B01, 0x243185BE, 0x550C7DC3, 0x72BE5D74, 0x80DEB1FE, 0xC9DC06A7, 0xC19BF174,
            0xE49B69C1, 0xEFBE4786, 0x0FC19DC6, 0x240CA1CC, 0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
            0x983E5152, 0xA831C66D, 0xB00327C8, 0xBF597FC7, 0xC6E00BF3, 0xD5A79147, 0x06CA6351, 0x14292967,
            0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13, 0x650A7354, 0x766A0ABB, 0x81C2C92E, 0x92722C85,
            0xA2BFE8A1, 0xA81A664B, 0xC24B8B70, 0xC76C51A3, 0xD192E819, 0xD6990624, 0xF40E3585, 0x106AA070,
            0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5, 0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3,
            0x748F82EE, 0x78A5636F, 0x84C87814, 0x8CC70208, 0x90BEFFFA, 0xA4506CEB, 0xBEF9A3F7, 0xC67178F2,
    };
    private static final int[][] CS64_COEFFICIENTS = {
            {(int) 3895366065L, 0xB32700D0},
            {(int) 1155409094L, 0x88DFF51D},
            {(int) 1005282748L, 0x29514038},
            {(int) 3365689651L, 0xB328CBDF},
            {(int) 2367603217L, 0xD405B4D5},
            {(int) 827258325L, 0x26E55F3C},
            {(int) 3911487921L, 0x607801C6},
            {(int) 4037392853L, 0x82B2C1FB},
            {(int) 101076211L, 0xFA51A3DA},
            {(int) 3665427040L, 0x207CC464},
            {(int) 3201434976L, 0x3C3C74F3},
            {(int) 2314848760L, 0xD2D14B61},
            {(int) 905590982L, 0xBB04A2C1},
            {(int) 3410617286L, 0xC5626167}
    };

    private static final long WIN_EPOCH = 11644473600L;

    // ===== 小工具 =====
    private static int rol16(int v) {
        return (v << 16) | (v >>> 16);
    }

    private static int sigma0(int v) {
        return (v >>> 7) ^ (v << 25) ^ (v >>> 18) ^ (v << 14) ^ (v >>> 3);
    }

    private static int sigma1(int v) {
        return (v >>> 17) ^ (v << 15) ^ (v >>> 19) ^ (v << 13) ^ (v >>> 10);
    }

    private static int[] wordsLe4Even(byte[] data) {
        int pad = (4 - (data.length % 4)) % 4;
        byte[] p = new byte[data.length + pad];
        System.arraycopy(data, 0, p, 0, data.length);
        int n = p.length / 4;
        if (n % 2 == 1) {
            n++;
        }
        int[] w = new int[n];
        for (int i = 0; i < p.length / 4; i++) {
            w[i] = (p[i * 4] & 0xFF) | ((p[i * 4 + 1] & 0xFF) << 8)
                    | ((p[i * 4 + 2] & 0xFF) << 16) | ((p[i * 4 + 3] & 0xFF) << 24);
        }
        return w;
    }

    private static void expand(int[] w, int firstWord) {
        for (int i = firstWord; i < 64; i++) {
            int x = w[i - 2];
            int y = w[i - 15];
            w[i] = sigma1(x) + w[i - 7] + sigma0(y) + w[i - 16];
        }
    }

    private static int[] rounds(int[] state, int[] w, int firstRound, int[] constants) {
        int a = state[0], b = state[1], c = state[2], d = state[3];
        int e = state[4], f = state[5], g = state[6], h = state[7];
        int start = Math.max(0, firstRound);
        for (int i = start; i < 64; i++) {
            // Σ1(e)=ROTR6^ROTR11^ROTR25, Σ0(a)=ROTR2^ROTR13^ROTR22（必须是循环右移）
            int s1 = Integer.rotateRight(e, 6) ^ Integer.rotateRight(e, 11) ^ Integer.rotateRight(e, 25);
            int s0 = Integer.rotateRight(a, 2) ^ Integer.rotateRight(a, 13) ^ Integer.rotateRight(a, 22);
            int t1 = h + s1 + (g ^ (e & (f ^ g))) + constants[i] + w[i];
            int t2 = s0 + ((a & b) | (c & (a | b)));
            h = g;
            g = f;
            f = e;
            e = d + t1;
            d = c;
            c = b;
            b = a;
            a = t1 + t2;
        }
        return new int[]{a, b, c, d, e, f, g, h};
    }

    private static int[] sha256Init(byte[] first7) {
        int[] w = new int[64];
        for (int i = 0; i < 14; i++) {
            w[i] = 0;
        }
        w[14] = ((first7[0] & 0xFF) << 16) | ((first7[1] & 0xFF) << 8) | (first7[2] & 0xFF);
        w[15] = ((first7[3] & 0xFF) << 24) | ((first7[4] & 0xFF) << 16)
                | ((first7[5] & 0xFF) << 8) | (first7[6] & 0xFF);
        for (int i = 16; i < 30; i++) {
            int v = SHA256_SCHEDULE[i - 16];
            if (i - 2 >= 14) {
                v += (i == 16) ? (sigma1(w[i - 2]) ^ SHA256_SIGMA1_ADJUSTMENT) : sigma1(w[i - 2]);
            }
            if (i - 7 >= 14) {
                v += w[i - 7];
            }
            if (i - 15 >= 14) {
                v += (i == 29) ? (sigma0(w[i - 15]) ^ SHA256_SIGMA0_ADJUSTMENT) : sigma0(w[i - 15]);
            }
            w[i] = v;
        }
        w[30] = sigma1(w[28]) + w[23] + sigma0(w[15]) + w[14]
                + SHA256_ADJUSTMENT - SHA256_ROUND_CONSTANTS[14];
        expand(w, 31);
        int[] working = rounds(SHA256_STATE, w, 14, SHA256_BLOCK_CONSTANTS);
        int[] out = new int[8];
        for (int i = 0; i < 8; i++) {
            out[i] = SHA256_INITIAL[i] + working[i];
        }
        return out;
    }

    public static byte[] sha256Digest(byte[] data) {
        if (data.length < 7) {
            throw new IllegalArgumentException("need >=7 bytes");
        }
        int length = 57 + data.length;
        int tailLen = data.length - 7;
        int zeros = (55 - length) % 64;
        if (zeros < 0) {
            zeros += 64;
        }
        byte[] padded = new byte[tailLen + 1 + zeros + 8];
        System.arraycopy(data, 7, padded, 0, tailLen);
        padded[tailLen] = (byte) 0x80;
        long bits = ((long) length) * 8L;
        for (int i = 0; i < 8; i++) {
            padded[padded.length - 1 - i] = (byte) ((bits >>> (8 * i)) & 0xFF);
        }
        byte[] first7 = new byte[7];
        System.arraycopy(data, 0, first7, 0, 7);
        int[] state = sha256Init(first7);
        for (int off = 0; off < padded.length; off += 64) {
            int[] w = new int[64];
            for (int i = 0; i < 16; i++) {
                int base = off + i * 4;
                w[i] = ((padded[base] & 0xFF) << 24) | ((padded[base + 1] & 0xFF) << 16)
                        | ((padded[base + 2] & 0xFF) << 8) | (padded[base + 3] & 0xFF);
            }
            expand(w, 16);
            int[] working = rounds(state, w, 0, SHA256_ROUND_CONSTANTS);
            for (int i = 0; i < 8; i++) {
                state[i] += working[i];
            }
        }
        byte[] digest = new byte[32];
        for (int i = 0; i < 8; i++) {
            digest[i * 4] = (byte) ((state[i] >>> 24) & 0xFF);
            digest[i * 4 + 1] = (byte) ((state[i] >>> 16) & 0xFF);
            digest[i * 4 + 2] = (byte) ((state[i] >>> 8) & 0xFF);
            digest[i * 4 + 3] = (byte) (state[i] & 0xFF);
        }
        return digest;
    }

    private static int[] cs64Digest(byte[] data, byte[] digest) {
        int keyA = (digest[0] & 0xFF) | ((digest[1] & 0xFF) << 8)
                | ((digest[2] & 0xFF) << 16) | ((digest[3] & 0xFF) << 24);
        int keyB = (digest[4] & 0xFF) | ((digest[5] & 0xFF) << 8)
                | ((digest[6] & 0xFF) << 16) | ((digest[7] & 0xFF) << 24);
        keyA |= 1;
        keyB |= 1;
        int[] factors = {keyA * CS64_FACTOR, keyB * CS64_FACTOR};
        int nCoef = CS64_COEFFICIENTS.length;
        byte[] d2 = new byte[data.length + 1];
        System.arraycopy(data, 0, d2, 1, data.length);
        int[] ws = wordsLe4Even(d2);
        int n = nCoef + ws.length;
        int[] terms = new int[n];
        int[] offsets = new int[n];
        for (int i = 0; i < nCoef; i++) {
            terms[i] = CS64_COEFFICIENTS[i][0] * factors[i % 2];
            offsets[i] = CS64_COEFFICIENTS[i][1];
        }
        for (int i = 0; i < ws.length; i++) {
            int word = ws[i];
            int term = word * ((i % 2 == 0) ? keyA : keyB);
            int offset = rol16(word) * ((i % 2 == 0) ? 0xEF0569FB : 0xC31713DB);
            if (i == 0) {
                term += CS64_ADJUSTMENT0 * factors[0];
                offset += CS64_ADJUSTMENT1;
            }
            terms[nCoef + i] = term;
            offsets[nCoef + i] = offset;
        }
        int swapAcc = 0, swapLast = 0, state = 0, acc = 0;
        for (int i = 0; i < terms.length; i += 2) {
            int x = terms[i], y = terms[i + 1];
            int t = rol16(offsets[i] + x);
            int q = t * 0x76F50F34;
            swapAcc += rol16(q) * 0xC3EFEA97 + q;
            t = rol16(offsets[i + 1] + y);
            q = t * 0x1881CE3C;
            swapLast = rol16(q) * 0x35BD1EC9 + q;
            swapAcc += swapLast;

            state = state * keyA + x;
            state = rol16(state) * 0xCF98B111;
            state = rol16(state) * 0x87085B9F;
            state = rol16(state) * 0x12CEB96D;
            state = rol16(state) * 0x257E1D83;
            acc += state;
            t = state * keyB + y;
            t = rol16(t) * 0xA27416F5;
            t = rol16(t) * 0xD38396FF;
            state = rol16(rol16(t) * 0x7C932B89) * 0xBFA49F69;
            acc += state;
        }
        return new int[]{swapLast ^ state, swapAcc ^ acc};
    }

    /** 生成 Sec-MS-GEC v2（形如 "16位hex-64位hex"）。 */
    public static String secMsGecV2(long unixSeconds) {
        long ticks = unixSeconds + WIN_EPOCH;
        ticks -= ticks % 300;
        ticks *= 10000000L;
        byte[] toHash = (ticks + "6A5AA1D4EAFF4E9FB37E23D68491D6F4").getBytes(StandardCharsets.US_ASCII);
        byte[] digest = sha256Digest(toHash);
        int[] cs = cs64Digest(toHash, digest);
        // struct.pack("<II", a, b).hex().upper() —— 小端字节序
        StringBuilder sb = new StringBuilder();
        for (int v : cs) {
            for (int i = 0; i < 4; i++) {
                sb.append(String.format("%02X", (v >>> (8 * i)) & 0xFF));
            }
        }
        sb.append('-');
        for (byte b : digest) {
            sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
    }

}
