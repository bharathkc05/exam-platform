package testsupport;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

/** Generates throwaway ES256 key material in the PEM layout expected by {@code app.jwt.signing-key-pem}. */
public final class TestJwtKeys {

    private TestJwtKeys() {
    }

    public static String newPem() {
        return toPem(newKeyPair("secp256r1"));
    }

    /** A PEM for a key on the given curve, e.g. {@code secp384r1}, to test curve validation. */
    public static String newPem(String curve) {
        return toPem(newKeyPair(curve));
    }

    /** A PEM whose public key does not belong to its private key. */
    public static String mismatchedPem() {
        KeyPair a = newKeyPair("secp256r1");
        KeyPair b = newKeyPair("secp256r1");
        return block("PRIVATE KEY", a.getPrivate().getEncoded()) + block("PUBLIC KEY", b.getPublic().getEncoded());
    }

    private static KeyPair newKeyPair(String curve) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec(curve));
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String toPem(KeyPair pair) {
        return block("PRIVATE KEY", pair.getPrivate().getEncoded()) + block("PUBLIC KEY", pair.getPublic().getEncoded());
    }

    private static String block(String label, byte[] der) {
        String body = Base64.getMimeEncoder(64, "\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII))
                .encodeToString(der);
        return "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----\n";
    }
}
