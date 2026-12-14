package vn.iot.thermo;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;

final class Secrets {
    private static final SecureRandom RANDOM = new SecureRandom();
    private Secrets() {}
    static String randomHex(int bytes) {
        byte[] value = new byte[bytes]; RANDOM.nextBytes(value); return HexFormat.of().formatHex(value);
    }
    static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    static boolean matches(String raw, String hash) {
        return raw != null && raw.length() <= 128 && MessageDigest.isEqual(
            hash(raw).getBytes(StandardCharsets.US_ASCII), hash.getBytes(StandardCharsets.US_ASCII));
    }
}
