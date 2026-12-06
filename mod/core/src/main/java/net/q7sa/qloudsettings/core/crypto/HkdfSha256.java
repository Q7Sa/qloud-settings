package net.q7sa.qloudsettings.core.crypto;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.util.Arrays;

/**
 * RFC 5869 HKDF-SHA256 implemented using JDK built-in {@link Mac}.
 */
public final class HkdfSha256 {
    private static final int HASH_LEN = 32;

    private HkdfSha256() {
    }

    public static byte[] deriveKey(byte[] ikm, byte[] salt, byte[] info, int length) {
        if (length <= 0 || length > 255 * HASH_LEN) {
            throw new IllegalArgumentException("Invalid HKDF output length: " + length);
        }
        byte[] actualSalt = (salt == null || salt.length == 0) ? new byte[HASH_LEN] : salt;
        byte[] prk = hmac(actualSalt, ikm);
        byte[] okm = new byte[length];
        byte[] t = new byte[0];
        int offset = 0;
        int counter = 1;

        while (offset < length) {
            byte[] input = new byte[t.length + (info != null ? info.length : 0) + 1];
            System.arraycopy(t, 0, input, 0, t.length);
            if (info != null) {
                System.arraycopy(info, 0, input, t.length, info.length);
            }
            input[input.length - 1] = (byte) counter;
            t = hmac(prk, input);
            int toCopy = Math.min(t.length, length - offset);
            System.arraycopy(t, 0, okm, offset, toCopy);
            offset += toCopy;
            counter++;
        }
        Arrays.fill(prk, (byte) 0);
        Arrays.fill(t, (byte) 0);
        return okm;
    }

    public static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
