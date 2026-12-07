package io.jarvis.c63phonemizer;

final class Digests {
    private Digests() {}

    static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(digits[(b & 255) >>> 4]).append(digits[b & 15]);
        return out.toString();
    }
}
