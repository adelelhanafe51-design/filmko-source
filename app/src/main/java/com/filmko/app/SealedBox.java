package com.filmko.app;

import java.math.BigInteger;
import java.security.SecureRandom;

/** libsodium crypto_box_seal بجافا صافية (X25519 + XSalsa20-Poly1305 + BLAKE2b)، عشان GitHub بيطلب أسرار المستودع بالشكل ده */
public final class SealedBox {
    private SealedBox() {}

    // ---------- X25519 (RFC 7748)
    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger A24 = BigInteger.valueOf(121665);

    private static BigInteger decodeLE(byte[] b) {
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) r[i] = b[b.length - 1 - i];
        return new BigInteger(1, r);
    }

    private static byte[] encodeLE(BigInteger v, int len) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[len];
        for (int i = 0; i < be.length && i < len + 1; i++) {
            int idx = be.length - 1 - i;
            if (i < len) out[i] = be[idx];
        }
        return out;
    }

    public static byte[] x25519(byte[] scalar, byte[] u) {
        byte[] k = scalar.clone();
        k[0] &= (byte) 248; k[31] &= 127; k[31] |= 64;
        BigInteger kk = decodeLE(k);
        byte[] uc = u.clone(); uc[31] &= 127;
        BigInteger x1 = decodeLE(uc).mod(P);
        BigInteger x2 = BigInteger.ONE, z2 = BigInteger.ZERO, x3 = x1, z3 = BigInteger.ONE;
        int swap = 0;
        for (int t = 254; t >= 0; t--) {
            int kt = kk.testBit(t) ? 1 : 0;
            swap ^= kt;
            if (swap == 1) { BigInteger a = x2; x2 = x3; x3 = a; a = z2; z2 = z3; z3 = a; }
            swap = kt;
            BigInteger A = x2.add(z2).mod(P), AA = A.multiply(A).mod(P);
            BigInteger B = x2.subtract(z2).mod(P), BB = B.multiply(B).mod(P);
            BigInteger E = AA.subtract(BB).mod(P);
            BigInteger C = x3.add(z3).mod(P), D = x3.subtract(z3).mod(P);
            BigInteger DA = D.multiply(A).mod(P), CB = C.multiply(B).mod(P);
            x3 = DA.add(CB).mod(P); x3 = x3.multiply(x3).mod(P);
            z3 = DA.subtract(CB).mod(P); z3 = z3.multiply(z3).mod(P); z3 = z3.multiply(x1).mod(P);
            x2 = AA.multiply(BB).mod(P);
            z2 = E.multiply(AA.add(A24.multiply(E)).mod(P)).mod(P);
        }
        if (swap == 1) { BigInteger a = x2; x2 = x3; x3 = a; a = z2; z2 = z3; z3 = a; }
        BigInteger res = x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P);
        return encodeLE(res, 32);
    }

    // ---------- Salsa20 core / HSalsa20 / XSalsa20
    private static int rotl(int v, int c) { return (v << c) | (v >>> (32 - c)); }
    private static int le32(byte[] b, int o) { return (b[o] & 255) | ((b[o + 1] & 255) << 8) | ((b[o + 2] & 255) << 16) | ((b[o + 3] & 255) << 24); }
    private static void put32(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8); b[o + 2] = (byte) (v >>> 16); b[o + 3] = (byte) (v >>> 24); }
    private static final byte[] SIGMA = "expand 32-byte k".getBytes();

    private static int[] rounds(int[] in) {
        int[] x = in.clone();
        for (int i = 0; i < 20; i += 2) {
            x[4] ^= rotl(x[0] + x[12], 7); x[8] ^= rotl(x[4] + x[0], 9); x[12] ^= rotl(x[8] + x[4], 13); x[0] ^= rotl(x[12] + x[8], 18);
            x[9] ^= rotl(x[5] + x[1], 7); x[13] ^= rotl(x[9] + x[5], 9); x[1] ^= rotl(x[13] + x[9], 13); x[5] ^= rotl(x[1] + x[13], 18);
            x[14] ^= rotl(x[10] + x[6], 7); x[2] ^= rotl(x[14] + x[10], 9); x[6] ^= rotl(x[2] + x[14], 13); x[10] ^= rotl(x[6] + x[2], 18);
            x[3] ^= rotl(x[15] + x[11], 7); x[7] ^= rotl(x[3] + x[15], 9); x[11] ^= rotl(x[7] + x[3], 13); x[15] ^= rotl(x[11] + x[7], 18);
            x[1] ^= rotl(x[0] + x[3], 7); x[2] ^= rotl(x[1] + x[0], 9); x[3] ^= rotl(x[2] + x[1], 13); x[0] ^= rotl(x[3] + x[2], 18);
            x[6] ^= rotl(x[5] + x[4], 7); x[7] ^= rotl(x[6] + x[5], 9); x[4] ^= rotl(x[7] + x[6], 13); x[5] ^= rotl(x[4] + x[7], 18);
            x[11] ^= rotl(x[10] + x[9], 7); x[8] ^= rotl(x[11] + x[10], 9); x[9] ^= rotl(x[8] + x[11], 13); x[10] ^= rotl(x[9] + x[8], 18);
            x[12] ^= rotl(x[15] + x[14], 7); x[13] ^= rotl(x[12] + x[15], 9); x[14] ^= rotl(x[13] + x[12], 13); x[15] ^= rotl(x[14] + x[13], 18);
        }
        return x;
    }

    private static int[] state(byte[] key, byte[] n16) {
        int[] s = new int[16];
        s[0] = le32(SIGMA, 0); s[5] = le32(SIGMA, 4); s[10] = le32(SIGMA, 8); s[15] = le32(SIGMA, 12);
        for (int i = 0; i < 4; i++) { s[1 + i] = le32(key, 4 * i); s[11 + i] = le32(key, 16 + 4 * i); }
        for (int i = 0; i < 4; i++) s[6 + i] = le32(n16, 4 * i);
        return s;
    }

    private static byte[] hsalsa20(byte[] key, byte[] n16) {
        int[] x = rounds(state(key, n16));
        byte[] out = new byte[32];
        int[] idx = {0, 5, 10, 15, 6, 7, 8, 9};
        for (int i = 0; i < 8; i++) put32(out, 4 * i, x[idx[i]]);
        return out;
    }

    private static byte[] xsalsa20(byte[] key, byte[] nonce24, int len) {
        byte[] sub = hsalsa20(key, java.util.Arrays.copyOfRange(nonce24, 0, 16));
        byte[] out = new byte[len];
        long ctr = 0;
        for (int pos = 0; pos < len; pos += 64, ctr++) {
            byte[] n16 = new byte[16];
            System.arraycopy(nonce24, 16, n16, 0, 8);
            put32(n16, 8, (int) ctr); put32(n16, 12, (int) (ctr >>> 32));
            int[] in = state(sub, n16);
            int[] x = rounds(in);
            for (int i = 0; i < 16; i++) x[i] += in[i];
            byte[] blk = new byte[64];
            for (int i = 0; i < 16; i++) put32(blk, 4 * i, x[i]);
            System.arraycopy(blk, 0, out, pos, Math.min(64, len - pos));
        }
        return out;
    }

    // ---------- Poly1305
    private static byte[] poly1305(byte[] key, byte[] msg) {
        byte[] rb = java.util.Arrays.copyOfRange(key, 0, 16);
        rb[3] &= 15; rb[7] &= 15; rb[11] &= 15; rb[15] &= 15; rb[4] &= 252; rb[8] &= 252; rb[12] &= 252;
        BigInteger r = decodeLE(rb), p = BigInteger.ONE.shiftLeft(130).subtract(BigInteger.valueOf(5)), a = BigInteger.ZERO;
        for (int i = 0; i < msg.length; i += 16) {
            int n = Math.min(16, msg.length - i);
            byte[] blk = new byte[n + 1];
            System.arraycopy(msg, i, blk, 0, n); blk[n] = 1;
            a = a.add(decodeLE(blk)).multiply(r).mod(p);
        }
        a = a.add(decodeLE(java.util.Arrays.copyOfRange(key, 16, 32)));
        return encodeLE(a.mod(BigInteger.ONE.shiftLeft(128)), 16);
    }

    // ---------- BLAKE2b (من غير مفتاح)
    private static final long[] IV = {0x6a09e667f3bcc908L, 0xbb67ae8584caa73bL, 0x3c6ef372fe94f82bL, 0xa54ff53a5f1d36f1L, 0x510e527fade682d1L, 0x9b05688c2b3e6c1fL, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L};
    private static final byte[][] SG = {
        {0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15}, {14,10,4,8,9,15,13,6,1,12,0,2,11,7,5,3}, {11,8,12,0,5,2,15,13,10,14,3,6,7,1,9,4},
        {7,9,3,1,13,12,11,14,2,6,5,10,4,0,15,8}, {9,0,5,7,2,4,10,15,14,1,11,12,6,8,3,13}, {2,12,6,10,0,11,8,3,4,13,7,5,15,14,1,9},
        {12,5,1,15,14,13,4,10,0,7,6,3,9,2,8,11}, {13,11,7,14,12,1,3,9,5,0,15,4,8,6,2,10}, {6,15,14,9,11,3,0,8,12,2,13,7,1,4,10,5},
        {10,2,8,4,7,6,1,5,15,11,9,14,3,12,13,0}};

    private static void g(long[] v, int a, int b, int c, int d, long x, long y) {
        v[a] = v[a] + v[b] + x; v[d] = Long.rotateRight(v[d] ^ v[a], 32);
        v[c] = v[c] + v[d]; v[b] = Long.rotateRight(v[b] ^ v[c], 24);
        v[a] = v[a] + v[b] + y; v[d] = Long.rotateRight(v[d] ^ v[a], 16);
        v[c] = v[c] + v[d]; v[b] = Long.rotateRight(v[b] ^ v[c], 63);
    }

    private static byte[] blake2b(byte[] data, int outLen) {
        long[] h = IV.clone();
        h[0] ^= 0x01010000L ^ outLen;
        int n = data.length;
        int blocks = Math.max(1, (n + 127) / 128);
        for (int bi = 0; bi < blocks; bi++) {
            byte[] blk = new byte[128];
            int off = bi * 128, len = Math.max(0, Math.min(128, n - off));
            if (len > 0) System.arraycopy(data, off, blk, 0, len);
            long[] m = new long[16];
            for (int i = 0; i < 16; i++) { long w = 0; for (int j = 7; j >= 0; j--) w = (w << 8) | (blk[i * 8 + j] & 255L); m[i] = w; }
            long[] v = new long[16];
            System.arraycopy(h, 0, v, 0, 8); System.arraycopy(IV, 0, v, 8, 8);
            v[12] ^= (long) (off + len);
            if (bi == blocks - 1) v[14] = ~v[14];
            for (int r = 0; r < 12; r++) {
                byte[] s = SG[r % 10];
                g(v, 0, 4, 8, 12, m[s[0]], m[s[1]]); g(v, 1, 5, 9, 13, m[s[2]], m[s[3]]);
                g(v, 2, 6, 10, 14, m[s[4]], m[s[5]]); g(v, 3, 7, 11, 15, m[s[6]], m[s[7]]);
                g(v, 0, 5, 10, 15, m[s[8]], m[s[9]]); g(v, 1, 6, 11, 12, m[s[10]], m[s[11]]);
                g(v, 2, 7, 8, 13, m[s[12]], m[s[13]]); g(v, 3, 4, 9, 14, m[s[14]], m[s[15]]);
            }
            for (int i = 0; i < 8; i++) h[i] ^= v[i] ^ v[i + 8];
        }
        byte[] out = new byte[outLen];
        for (int i = 0; i < outLen; i++) out[i] = (byte) (h[i / 8] >>> (8 * (i % 8)));
        return out;
    }

    /** يقفل رسالة بالمفتاح العام (32 بايت) بنفس صيغة libsodium crypto_box_seal */
    public static byte[] seal(byte[] msg, byte[] pk) { return seal(msg, pk, null); }

    static byte[] seal(byte[] msg, byte[] pk, byte[] fixedEsk) {
        byte[] esk = fixedEsk;
        if (esk == null) { esk = new byte[32]; new SecureRandom().nextBytes(esk); }
        byte[] base = new byte[32]; base[0] = 9;
        byte[] epk = x25519(esk, base);
        byte[] nin = new byte[64];
        System.arraycopy(epk, 0, nin, 0, 32); System.arraycopy(pk, 0, nin, 32, 32);
        byte[] nonce = blake2b(nin, 24);
        byte[] k = hsalsa20(x25519(esk, pk), new byte[16]);
        byte[] ks = xsalsa20(k, nonce, 32 + msg.length);
        byte[] c = new byte[msg.length];
        for (int i = 0; i < msg.length; i++) c[i] = (byte) (msg[i] ^ ks[32 + i]);
        byte[] tag = poly1305(java.util.Arrays.copyOfRange(ks, 0, 32), c);
        byte[] out = new byte[32 + 16 + c.length];
        System.arraycopy(epk, 0, out, 0, 32); System.arraycopy(tag, 0, out, 32, 16); System.arraycopy(c, 0, out, 48, c.length);
        return out;
    }
}
