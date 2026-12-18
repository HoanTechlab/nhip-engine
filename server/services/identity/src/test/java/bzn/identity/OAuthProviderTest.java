package bzn.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OAuthProviderTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final String CALLBACK = "https://example.invalid/identity/oauth/";

    @Test
    void googleChecksSignatureAudienceIssuerNonceAndExpiry() throws Exception {
        var rsa = new RSAKeyGenerator(2048).keyID("test").generate();
        var token = new AtomicReference<String>();
        var provider = new OAuthProvider.Google("example", "test-secret", CALLBACK + "google/callback", () -> NOW, b -> {
            var request = b.build();
            if ("GET".equals(request.method())) {
                assertThat(request.uri().getHost()).isEqualTo("www.googleapis.com");
                return new JWKSet(rsa.toPublicJWK()).toJSONObject();
            }
            assertThat(request.uri().getHost()).isEqualTo("oauth2.googleapis.com");
            return Map.of("id_token", token.get());
        });
        assertThat(provider.authorize("state", "key")).contains("code_challenge_method=S256", "state=state",
                "code_challenge=" + OAuthProvider.digest("key"), "scope=openid").doesNotContain("test-secret");
        var impostor = new RSAKeyGenerator(2048).generate();
        for (String issue : java.util.List.of("ok", "wrong-key", "aud", "iss", "exp", "nonce", "azp")) {
            var claims = new JWTClaimsSet.Builder().subject("player123")
                    .issuer(issue.equals("iss") ? "other" : "https://accounts.google.com")
                    .audience(issue.equals("aud") ? "other" : "example")
                    .claim("azp", issue.equals("azp") ? "other" : "example")
                    .claim("nonce", OAuthProvider.digest(issue.equals("nonce") ? "other" : "nonce/key"))
                    .issueTime(new Date(NOW)).expirationTime(new Date(issue.equals("exp") ? NOW : NOW + 100_000))
                    .build();
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
            jwt.sign(new RSASSASigner(issue.equals("wrong-key") ? impostor : rsa));
            token.set(jwt.serialize());
            if (issue.equals("ok")) assertThat(provider.subject("code", "key")).isEqualTo("player123");
            else assertThatThrownBy(() -> provider.subject("code", "key")).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void facebookRejectsAppTokensWrongAppExpiredOrInvalidTokensWithoutNeedingEmail() throws Exception {
        var data = new java.util.HashMap<String,Object>();
        data.put("app_id", 12345);
        data.put("is_valid", true);
        data.put("user_id", "147");
        data.put("expires_at", NOW / 1000 + 600);
        data.put("type", "USER");
        var fb = new OAuthProvider.Facebook("12345", "test-secret", CALLBACK + "facebook/callback", () -> NOW, b -> {
            var req = b.build();
            assertThat(req.uri().getHost()).isEqualTo("graph.facebook.com");
            if (req.uri().getPath().endsWith("/debug_token")) {
                assertThat(req.headers().firstValue("Authorization")).isPresent();
                return Map.of("data", data);
            }
            return Map.of("access_token", "only-for-test");
        });
        assertThat(fb.authorize("abc", "binding")).contains("state=abc").doesNotContain("email", "test-secret");
        assertThat(fb.subject("code", "binding")).isEqualTo("147");
        Map.of("app_id", 6789, "expires_at", 1L, "is_valid", false, "user_id", "", "type", "APP")
                .forEach((field, value) -> {
                    Object old = data.put(field, value);
                    assertThatThrownBy(() -> fb.subject("code", "binding")).isInstanceOf(IllegalArgumentException.class);
                    data.put(field, old);
                });
    }
}
