package bzn.gateway.auth;

import bzn.core.time.Clock;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * Kiểm JWT ngắn hạn tại chỗ bằng tập khoá công khai (JWKS). Chỉ nhận ES256 và khoá có {@code kid};
 * từ chối mọi thuật toán khác (kể cả "none" và HS*) để không bị đánh lừa đổi thuật toán.
 *
 * <p>EdDSA (ADR-0002 cho phép) chưa bật: nimbus cần thêm thư viện Tink cho Ed25519; xem báo cáo S2.
 */
public final class JwtVerifier {

    /** Kết quả kiểm: user và thời điểm hết hạn của token. */
    public record Verified(long userId, long expiryMs, long issuedMs) {
    }

    private volatile Map<String, JWSVerifier> verifiers;
    private final String issuer;
    private final String audience;
    private final long skewMs;
    private final Clock clock;

    public JwtVerifier(JWKSet jwks, String issuer, String audience, long skewMs, Clock clock) {
        this.issuer = issuer;
        this.audience = audience;
        this.skewMs = skewMs;
        this.clock = clock;
        replaceKeys(jwks);
    }

    /** Dựng đầy đủ bảng mới trước khi thay bảng đang dùng trên các luồng nhận WebSocket. */
    public void replaceKeys(JWKSet jwks) {
        Map<String, JWSVerifier> replacement = new HashMap<>();
        for (JWK k : jwks.getKeys()) {
            if (!(k instanceof ECKey ec) || !Curve.P_256.equals(ec.getCurve()) || k.getKeyID() == null
                    || k.getKeyID().isBlank() || ec.isPrivate() || replacement.containsKey(k.getKeyID())) {
                throw new IllegalArgumentException("JWKS cần các khoá P-256 công khai có kid riêng");
            }
            try {
                replacement.put(k.getKeyID(), new ECDSAVerifier(ec));
            } catch (com.nimbusds.jose.JOSEException e) {
                throw new IllegalArgumentException("Khoá JWKS không dùng được", e);
            }
        }
        if (replacement.isEmpty()) {
            throw new IllegalArgumentException("JWKS không có khoá EC (ES256) nào có kid");
        }
        verifiers = Map.copyOf(replacement);
    }

    public Verified verify(String token) throws AuthException {
        SignedJWT jwt;
        try {
            jwt = SignedJWT.parse(token);
        } catch (java.text.ParseException e) {
            throw new AuthException("không đọc được JWT", e);
        }
        if (!JWSAlgorithm.ES256.equals(jwt.getHeader().getAlgorithm())) {
            throw new AuthException("thuật toán không được phép: " + jwt.getHeader().getAlgorithm());
        }
        String kid = jwt.getHeader().getKeyID();
        JWSVerifier verifier = kid == null ? null : verifiers.get(kid);
        if (verifier == null) {
            throw new AuthException("kid không có trong JWKS");
        }
        try {
            if (!jwt.verify(verifier)) {
                throw new AuthException("chữ ký sai");
            }
            JWTClaimsSet c = jwt.getJWTClaimsSet();
            long now = clock.millis();
            Date exp = c.getExpirationTime();
            if (exp == null) {
                throw new AuthException("thiếu exp");
            }
            if (exp.getTime() + skewMs < now) {
                throw new AuthException("token hết hạn");
            }
            Date nbf = c.getNotBeforeTime();
            if (nbf != null && nbf.getTime() - skewMs > now) {
                throw new AuthException("token chưa tới hạn dùng (nbf)");
            }
            if (!issuer.equals(c.getIssuer())) {
                throw new AuthException("iss sai");
            }
            if (c.getAudience() == null || !c.getAudience().contains(audience)) {
                throw new AuthException("aud sai");
            }
            long user;
            try {
                user = Long.parseUnsignedLong(c.getSubject());
            } catch (NumberFormatException e) {
                throw new AuthException("sub không phải mã user", e);
            }
            if (user == 0) {
                throw new AuthException("sub bằng 0");
            }
            Date issued = c.getIssueTime();
            if (issued != null && issued.getTime() > now + skewMs) throw new AuthException("Thời điểm cấp chưa hợp lệ");
            return new Verified(user, exp.getTime(), issued == null ? 0 : issued.getTime());
        } catch (com.nimbusds.jose.JOSEException | java.text.ParseException e) {
            throw new AuthException("JWT không kiểm được", e);
        }
    }
}
