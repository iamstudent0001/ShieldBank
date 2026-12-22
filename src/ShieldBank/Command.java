package ShieldBank;

import java.security.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Command pattern: one signed instruction for CityController. */
record Command(String user, String action, String target, long timestamp, String nonce) {
    String payload() { return String.join("|", user, action, target, Long.toString(timestamp), nonce); }

    String sign(PrivateKey key) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key);
            s.update(payload().getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(s.sign());
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    boolean verify(String signature, PublicKey key) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update(payload().getBytes(StandardCharsets.UTF_8));
            return s.verify(Base64.getUrlDecoder().decode(signature));
        } catch (GeneralSecurityException | IllegalArgumentException e) { return false; }
    }
}
