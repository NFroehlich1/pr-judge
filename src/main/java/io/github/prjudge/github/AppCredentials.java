package io.github.prjudge.github;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import static io.github.prjudge.Json.MAPPER;

public final class AppCredentials {
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final String clientId;
    private final PrivateKey key;

    public AppCredentials(String clientId, Path pem) throws Exception {
        if (clientId.isBlank()) throw new IllegalArgumentException("Missing GitHub App client ID");
        this.clientId = clientId;
        String encoded = Files.readString(pem).replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
        key = KeyFactory.getInstance("RSA").generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encoded)));
    }

    String token() throws Exception {
        long now = Instant.now().getEpochSecond();
        String header = encode(Map.of("alg", "RS256", "typ", "JWT"));
        String claims = encode(Map.of("iss", clientId, "iat", now - 60, "exp", now + 540));
        String message = header + "." + claims;
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(key);
        signer.update(message.getBytes(StandardCharsets.US_ASCII));
        return message + "." + URL_ENCODER.encodeToString(signer.sign());
    }

    private static String encode(Object value) {
        return URL_ENCODER.encodeToString(MAPPER.writeValueAsBytes(value));
    }
}
