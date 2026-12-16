package app.template.extension.trakt;

public final class TraktPkceTest {
    public static void main(String[] args) {
        // RFC 7636 appendix B.
        require("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM".equals(
                TraktPkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")), "RFC 7636 example challenge");

        String verifier = TraktPkce.newVerifier();
        require(verifier.length() >= 43 && verifier.length() <= 128, "verifier length in range");
        require(verifier.matches("[A-Za-z0-9\\-._~]+"), "verifier uses only unreserved characters");
        require(!verifier.equals(TraktPkce.newVerifier()), "verifiers differ");

        String challenge = TraktPkce.challenge(verifier);
        require(challenge.length() == 43 && challenge.matches("[A-Za-z0-9_-]+"), "challenge is 43 URL-safe characters");
        System.out.println("TraktPkceTest passed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
