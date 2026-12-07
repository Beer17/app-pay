package org.example;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

final class PeyWebhookVerifier {
    private static final long TIMESTAMP_TOLERANCE_SECONDS = 300;

    private PeyWebhookVerifier() {
    }

    static boolean verify(String secret, String webhookId, String timestamp, String signatures, byte[] body) {
        if (secret == null || !secret.startsWith("whsec_") || webhookId == null || webhookId.isBlank()
                || webhookId.length() > 256 || timestamp == null || !timestamp.matches("\\d{1,12}")
                || signatures == null || signatures.length() > 2048 || body == null) {
            return false;
        }

        long sentAt;
        byte[] key;
        try {
            sentAt = Long.parseLong(timestamp);
            key = Base64.getDecoder().decode(secret.substring("whsec_".length()));
        } catch (IllegalArgumentException exception) {
            return false;
        }
        long now = Instant.now().getEpochSecond();
        if (sentAt < now - TIMESTAMP_TOLERANCE_SECONDS || sentAt > now + TIMESTAMP_TOLERANCE_SECONDS
                || key.length == 0) {
            return false;
        }

        byte[] signedContent = (webhookId + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8);
        byte[] message = new byte[signedContent.length + body.length];
        System.arraycopy(signedContent, 0, message, 0, signedContent.length);
        System.arraycopy(body, 0, message, signedContent.length, body.length);
        byte[] expected;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            expected = Base64.getEncoder().encode(mac.doFinal(message));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", exception);
        }

        for (String signature : signatures.split(" ")) {
            if (signature.startsWith("v1,")) {
                byte[] candidate = signature.substring(3).getBytes(StandardCharsets.US_ASCII);
                if (MessageDigest.isEqual(expected, candidate)) {
                    return true;
                }
            }
        }
        return false;
    }
}