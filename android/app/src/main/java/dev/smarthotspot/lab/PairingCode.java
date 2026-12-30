package dev.smarthotspot.lab;

import java.util.Arrays;

/** Strict local parser for the single laptop in Step 8.8.3. Never log a scanned value. */
public final class PairingCode {
    private static final String DEMO = "TGDEMO1|laptop01|";
    private static final String LIVE = "TGPAIR1|laptop01|";
    private PairingCode() {}

    private static int nibble(char ch) {
        if (ch >= '0' && ch <= '9') return ch - '0';
        if (ch >= 'a' && ch <= 'f') return ch - 'a' + 10;
        return -1;
    }

    // Each prefix has 17 characters, followed by exactly 64 lowercase hex digits.
    private static byte[] decode(String text, String prefix) {
        if (text == null || text.length() != prefix.length() + 64 || !text.startsWith(prefix)) {
            return null;
        }
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            int pos = prefix.length() + i * 2;
            int a = nibble(text.charAt(pos));
            int b = nibble(text.charAt(pos + 1));
            if (a < 0 || b < 0) {
                Arrays.fill(key, (byte) 0);
                return null;
            }
            key[i] = (byte) ((a << 4) | b);
        }
        return key;
    }

    private static boolean demoBytes(byte[] data) {
        for (int i = 0; i < data.length; i++) {
            if (data[i] != (byte) i) return false;
        }
        return true;
    }

    public static boolean isDemo(String text) {
        byte[] bytes = decode(text, DEMO);
        if (bytes == null) return false;
        try {
            return demoBytes(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    // Callers must clear the returned buffer after use. Labels alone cannot establish trust.
    public static byte[] readPrivate(String text) {
        byte[] bytes = decode(text, LIVE);
        if (bytes == null) return null;
        boolean same = true;
        for (byte b : bytes) if (b != bytes[0]) same = false;
        if (same || demoBytes(bytes)) {
            Arrays.fill(bytes, (byte) 0);
            return null;
        }
        return bytes;
    }
}
