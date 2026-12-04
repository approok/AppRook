package com.approok.security;

import java.math.BigInteger;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.approok.core.json.JsonObject;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;

/**
 * Builds and checks RS256 access tokens for AppRook's OAuth flows. Use {@link #decode(String)} to
 * inspect the token and choose the issuer's public key. Call {@link #verify} before using any
 * claim to authorize a request.
 */
public final class OAuthAccessTokens {
    private static final String GRANT_CLAIM = "approok_grant_type";
    private static final String CLIENT_CREDENTIALS = "client_credentials";
    private static final String AUTHORIZATION_CODE = "authorization_code";
    private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();
    private static final Pattern SCOPE = Pattern.compile("[!#-\\[\\]-~]+");

    private OAuthAccessTokens() {
    }

    /**
     * Validates an issuer as an HTTPS URI with no query or trailing slash.
     *
     * @param value the configured issuer URI text
     * @return the validated issuer URI
     * @throws IllegalArgumentException if the issuer is missing or does not meet the URI
     *     restrictions
     */
    public static URI issuer(String value) {
        URI uri = httpsUri(value);
        if (uri.getRawQuery() != null || uri.getRawPath().endsWith("/")) {
            throw new IllegalArgumentException("The OAuth issuer must have no query or trailing slash");
        }
        return uri;
    }

    /**
     * Validates an HTTPS URI before using it in OAuth configuration.
     *
     * @param value the configured URI text
     * @return an HTTPS URI with a host and no user information or fragment
     * @throws IllegalArgumentException if the value is missing or fails validation
     */
    public static URI httpsUri(String value) {
        if (value == null) throw new IllegalArgumentException("An OAuth HTTPS URL is required");
        URI uri = URI.create(value);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("An OAuth HTTPS URL with a host is required");
        }
        return uri;
    }

    /**
     * Checks one OAuth scope name.
     *
     * @param value the single scope to validate
     * @return the supplied scope
     * @throws IllegalArgumentException if the value is missing or contains a character outside the
     *     OAuth scope syntax
     */
    public static String scope(String value) {
        if (value == null || !SCOPE.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid OAuth scope");
        }
        return value;
    }

    /**
     * Signs an access token with the client identifier as its subject.
     *
     * @param scopes the space-separated scopes to put in the token
     * @param publicKey the public key corresponding to the signing key
     * @param privateKey the private signing key
     * @param keyId the public signing key identifier
     * @param issuer the issuer identifier expected in the access token
     * @param audience the intended audience for the access token
     * @param clientId the client identifier
     * @param lifetimeSeconds the lifetime of the token in seconds
     * @return the signed token
     */
    public static String sign(RSAPublicKey publicKey, RSAPrivateKey privateKey, String keyId,
            String issuer, String audience, String clientId, String scopes, long lifetimeSeconds) {
        return sign(publicKey, privateKey, keyId, issuer, audience, clientId, clientId, scopes, lifetimeSeconds);
    }

    /**
     * Signs an access token for the supplied subject without adding a grant marker.
     *
     * @param scopes the space-separated scopes to put in the token
     * @param publicKey the public key corresponding to the signing key
     * @param privateKey the private signing key
     * @param keyId the public signing key identifier
     * @param issuer the issuer identifier expected in the access token
     * @param audience the intended audience for the access token
     * @param clientId the client identifier
     * @param subject the subject represented by the access token
     * @param lifetimeSeconds the lifetime of the token in seconds
     * @return the signed token
     */
    public static String sign(RSAPublicKey publicKey, RSAPrivateKey privateKey, String keyId,
            String issuer, String audience, String clientId, String subject, String scopes, long lifetimeSeconds) {
        return sign(publicKey, privateKey, keyId, issuer, audience, clientId, subject, scopes, lifetimeSeconds, null);
    }

    /**
     * Issues an access token after the authorization server verifies a Client Credentials grant.
     *
     * @param publicKey the public key corresponding to the signing key
     * @param privateKey the private signing key
     * @param keyId the public signing key identifier
     * @param issuer the issuer identifier expected in the access token
     * @param audience the intended audience for the access token
     * @param clientId the client identifier
     * @param scopes the permissions represented by the OAuth scopes
     * @param lifetimeSeconds the lifetime of the token in seconds
     * @return the signed access token for the client
     */
    public static String signClientCredentials(RSAPublicKey publicKey, RSAPrivateKey privateKey, String keyId,
            String issuer, String audience, String clientId, String scopes, long lifetimeSeconds) {
        return sign(publicKey, privateKey, keyId, issuer, audience, clientId, clientId, scopes, lifetimeSeconds,
                CLIENT_CREDENTIALS);
    }

    /**
     * Issues an access token for a user who completed AppRook's Authorization Code grant.
     *
     * @param publicKey the public key corresponding to the signing key
     * @param privateKey the private signing key
     * @param keyId the public signing key identifier
     * @param issuer the issuer identifier expected in the access token
     * @param audience the intended audience for the access token
     * @param clientId the client identifier
     * @param subject the subject represented by the access token
     * @param scopes the permissions represented by the OAuth scopes
     * @param lifetimeSeconds the lifetime of the token in seconds
     * @return the signed access token for the user
     */
    public static String signUser(RSAPublicKey publicKey, RSAPrivateKey privateKey, String keyId,
            String issuer, String audience, String clientId, String subject, String scopes, long lifetimeSeconds) {
        return sign(publicKey, privateKey, keyId, issuer, audience, clientId, subject, scopes, lifetimeSeconds,
                AUTHORIZATION_CODE);
    }

    private static String sign(RSAPublicKey publicKey, RSAPrivateKey privateKey, String keyId,
            String issuer, String audience, String clientId, String subject, String scopes, long lifetimeSeconds,
            String grantType) {
        Instant now = Instant.now();
        var builder = JWT.create()
                .withHeader(Map.of("typ", "at+jwt"))
                .withKeyId(keyId)
                .withIssuer(issuer)
                .withAudience(audience)
                .withSubject(subject)
                .withClaim("client_id", clientId)
                .withClaim("scope", scopes)
                .withJWTId(UUID.randomUUID().toString())
                .withIssuedAt(Date.from(now))
                .withExpiresAt(Date.from(now.plusSeconds(lifetimeSeconds)));
        if (grantType != null) builder.withClaim(GRANT_CLAIM, grantType);
        return builder.sign(Algorithm.RSA256(publicKey, privateKey));
    }

    /**
     * Reads the AppRook Client Credentials marker after the caller has verified the token.
     *
     * @param verified the verified access token
     * @return whether the verified token represents client credentials
     */
    public static boolean isClientCredentials(DecodedJWT verified) {
        return CLIENT_CREDENTIALS.equals(verified.getClaim(GRANT_CLAIM).asString());
    }

    /**
     * Reads the AppRook user grant marker after the caller has verified the token.
     *
     * @param verified the verified access token
     * @return whether the verified token represents delegated user access
     */
    public static boolean isUserDelegated(DecodedJWT verified) {
        return AUTHORIZATION_CODE.equals(verified.getClaim(GRANT_CLAIM).asString());
    }

    /**
     * Decodes the token and checks its header format. Use the key ID to select the issuer's public
     * key, then verify the token before using its claims.
     *
     * @param token the encoded bearer token to inspect
     * @return the decoded, unverified token
     * @throws com.auth0.jwt.exceptions.JWTVerificationException if the token cannot be decoded or
     *     has an unsupported header
     */
    public static DecodedJWT decode(String token) {
        DecodedJWT jwt = JWT.decode(token);
        if (!"RS256".equals(jwt.getAlgorithm()) || jwt.getKeyId() == null || jwt.getKeyId().isBlank()
                || !("at+jwt".equalsIgnoreCase(jwt.getType())
                        || "application/at+jwt".equalsIgnoreCase(jwt.getType()))) {
            throw new JWTVerificationException("Unsupported access token");
        }
        return jwt;
    }

    /**
     * Checks the signature, issuer, audience, and required access-token claims. A token with no
     * scope claim has an empty scope set.
     *
     * @param jwt the decoded token to check
     * @param key the issuer's public verification key
     * @param issuer the issuer identifier expected in the access token
     * @param audience the intended audience for the access token
     * @return the verified subject, client identifier, and scopes
     * @throws com.auth0.jwt.exceptions.JWTVerificationException if verification fails or a
     *     required claim is missing
     * @throws IllegalArgumentException if a scope claim contains an invalid scope
     */
    public static Principal verify(DecodedJWT jwt, RSAPublicKey key, String issuer, String audience) {
        DecodedJWT verified = JWT.require(Algorithm.RSA256(key, null))
                .withIssuer(issuer).withAudience(audience).build().verify(jwt.getToken());
        String clientId = verified.getClaim("client_id").asString();
        if (verified.getExpiresAt() == null || verified.getIssuedAt() == null
                || missing(verified.getId()) || missing(verified.getSubject()) || missing(clientId)) {
            throw new JWTVerificationException("Incomplete access token");
        }
        String value = verified.getClaim("scope").asString();
        Set<String> scopes = value == null ? Set.of()
                : Set.copyOf(Arrays.stream(value.split(" ", -1)).map(OAuthAccessTokens::scope).toList());
        return new Principal(verified.getSubject(), clientId, scopes);
    }

    private static boolean missing(String value) {
        return value == null || value.isBlank();
    }

    /**
     * Derives the public key identifier from the SHA-256 digest of the encoded public key.
     *
     * @param key the public key to identify
     * @return the unpadded Base64 URL encoding of the digest
     * @throws java.security.GeneralSecurityException if the digest cannot be initialized
     */
    public static String keyId(RSAPublicKey key) throws GeneralSecurityException {
        return BASE64URL.encodeToString(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
    }

    /**
     * Builds the public JWK to publish for an RS256 signing key.
     *
     * @param key the public key to publish
     * @param keyId the public signing key identifier
     * @return the public RSA key fields and key identifier
     */
    public static JsonObject publicJwk(RSAPublicKey key, String keyId) {
        return new JsonObject().put("kty", "RSA").put("kid", keyId).put("use", "sig").put("alg", "RS256")
                .put("n", unsigned(key.getModulus())).put("e", unsigned(key.getPublicExponent()));
    }

    /**
     * Builds a verification key from a JWK's RSA modulus and exponent.
     *
     * @param jwk the public key object containing {@code n} and {@code e}
     * @return the RSA public key
     * @throws java.security.GeneralSecurityException if the RSA key cannot be constructed
     * @throws IllegalArgumentException if the encoded key data is invalid or the modulus is
     *     shorter than 2048 bits
     */
    public static RSAPublicKey readPublicJwk(JsonObject jwk) throws GeneralSecurityException {
        var decoder = Base64.getUrlDecoder();
        var modulus = new BigInteger(1, decoder.decode(jwk.getString("n")));
        var exponent = new BigInteger(1, decoder.decode(jwk.getString("e")));
        if (modulus.bitLength() < 2048) throw new IllegalArgumentException("RSA verification key is too small");
        return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
    }

    private static String unsigned(BigInteger number) {
        byte[] bytes = number.toByteArray();
        return BASE64URL.encodeToString(bytes[0] == 0 ? Arrays.copyOfRange(bytes, 1, bytes.length) : bytes);
    }

    /**
     * Represents the identity and permissions obtained from an access token after verification.
     *
     * @param subject the subject represented by the access token
     * @param clientId the client identifier
     * @param scopes the permissions carried by the verified access token
     */
    public record Principal(String subject, String clientId, Set<String> scopes) {
    }
}
