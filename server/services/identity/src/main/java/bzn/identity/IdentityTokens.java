package bzn.identity;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

final class IdentityTokens {

    private final JWSHeader header;
    private final ECDSASigner signer;
    private final JWKSet publicKeys;
    private final String issuer;
    private final String audience;

    IdentityTokens(JWKSet keys, String activeKid, String issuer, String audience) {
        List<JWK> published = new ArrayList<>();
        var seen = new HashSet<String>();
        ECKey signingKey = null;
        for (JWK key : keys.getKeys()) {
            if (!(key instanceof ECKey ec) || !Curve.P_256.equals(ec.getCurve())
                    || key.getKeyID() == null || key.getKeyID().isBlank() || !seen.add(key.getKeyID())) {
                throw new IllegalArgumentException("Tập khoá phải gồm các khoá P-256 có kid riêng");
            }
            published.add(ec.toPublicJWK());
            if (activeKid.equals(ec.getKeyID())) {
                signingKey = ec;
            }
        }
        if (signingKey == null || !signingKey.isPrivate() || issuer.isBlank() || audience.isBlank()) {
            throw new IllegalArgumentException("Thiếu khoá ký hoặc thông tin phát hành JWT");
        }
        try {
            this.signer = new ECDSASigner(signingKey);
        } catch (JOSEException e) {
            throw new IllegalArgumentException("Khoá ký ES256 không hợp lệ", e);
        }
        this.header = new JWSHeader.Builder(JWSAlgorithm.ES256).type(JOSEObjectType.JWT).keyID(activeKid).build();
        this.publicKeys = new JWKSet(published);
        this.issuer = issuer;
        this.audience = audience;
    }

    JWKSet publicKeys() {
        return publicKeys;
    }

    String sign(long userId, UUID sessionId, long issuedMs, long expiryMs) {
        SignedJWT jwt = new SignedJWT(header, new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject(Long.toString(userId))
                .claim("sid", sessionId.toString())
                .jwtID(UUID.randomUUID().toString())
                .issueTime(new Date(issuedMs))
                .notBeforeTime(new Date(issuedMs))
                .expirationTime(new Date(expiryMs))
                .build());
        try {
            jwt.sign(signer);
        } catch (JOSEException e) {
            throw new IllegalStateException("Không ký được JWT", e);
        }
        return jwt.serialize();
    }
}
