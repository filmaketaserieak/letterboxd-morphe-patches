package app.template.extension.trakt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * PKCE (RFC 7636) for Trakt apps that have no client secret. The verifier stays on the device; only
 * its SHA-256 challenge is sent when the device code is requested, and the verifier itself proves
 * who is polling for the token.
 */
public final class TraktPkce {
    private TraktPkce() {}

    /** A fresh high-entropy verifier: 64 random bytes as 86 URL-safe characters (limit is 43-128). */
    public static String newVerifier() {
        byte[] bytes = new byte[64];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** {@code BASE64URL(SHA256(verifier))}, the S256 code challenge. */
    public static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
