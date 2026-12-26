package com.approok.security;

import java.security.KeyStore;
import java.security.PublicKey;
import java.security.KeyStore.PrivateKeyEntry;
import java.security.cert.Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import javax.naming.OperationNotSupportedException;

import java.util.Map.Entry;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator.Builder;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.InvalidClaimException;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.exceptions.TokenExpiredException;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.approok.cache.QueueCache;
import static com.approok.cache.query.expr.Q.*;
import com.approok.cache.QueueEntry;
import com.approok.cache.query.eval.EvalResult;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.security.Token.Meta;
import com.approok.security.type.TokenStatus;
import com.approok.security.user.UserRepository;
import com.approok.security.utils.Util;

/**
 * Initializes signing material and issues or validates JWTs with a JSON application claim.
 * Use a configured JWT provider. With managed tokens, attach the active-token queue cache
 * before issuing or validating. A successful callback can carry an invalid token.
 */
public abstract class AbstractJWTAuthProvider extends AbstractAuthProvider {

	/** Creates a JWT auth provider with default field values. */
	public AbstractJWTAuthProvider() {
	}

	private QueueCache<Token.Meta> activeTokens;
	private volatile AuthOptions authOptions;

	/** Algorithm name. */
	protected Algorithm mAlgorithm;

	/** Private key entry. */
	protected PrivateKeyEntry mPrivateKeyEntry;

	/** Ppublic key. */
	protected PublicKey mPpublicKey;

	/**
	 * Creates and initializes a token provider.
	 * @param context owning application context
	 * @param authOptions options selecting signing material and token handling
	 * @param userRepository repository for credential authentication, or null for token-only use
	 * @return the initialized provider
	 * @throws Exception if the selected signing material cannot be initialized
	 */
	public static JWTAuthProviderImpl create(Context context, AuthOptions authOptions, UserRepository userRepository)
			throws Exception {
		Objects.requireNonNull(authOptions);
		JWTAuthProviderImpl authProvider = new JWTAuthProviderImpl();
		authProvider.setContext(context);
		authProvider.setAuthOptions(authOptions);
		authProvider.setUserRepository(userRepository);
		try {
			authProvider.initProvider();
		} catch (Exception e) {
			throw e;
		}
		return authProvider;
	}

	/**
	 * Initializes a provider for use without a user repository.
	 * @param context owning application context
	 * @param authOptions signing and verification settings
	 * @return the initialized provider
	 * @throws Exception if provider initialization fails
	 */
	public static JWTAuthProviderImpl create(Context context, AuthOptions authOptions) throws Exception {
		return create(context, authOptions, null);
	}

	/**
	 * Signs the supplied claim and optionally submits managed metadata to the token cache.
	 * Neither timestamp is inferred by this method. The callback reports token creation,
	 * while managed cache writes have their own completion.
	 * @param claim non-null application claim object
	 * @param issuer issuer to include, or null to use the configured issuer if present
	 * @param expiresAt required expiration instant
	 * @param issuedAt issue instant, or null to omit
	 * @param handler receives the signed token or a failure
	 */
	public void generateToken(JsonObject claim, String issuer, Instant expiresAt, Instant issuedAt,
			Handler<AsyncResult<Token>> handler) {

		if (expiresAt == null) {
			handler.handle(Future.failedFuture("Token expiration is required"));
			return;
		}
		String expectedIssuer = getAuthOptions().getExpectedIssuer();
		if (expectedIssuer != null && issuer != null && !expectedIssuer.equals(issuer)) {
			handler.handle(Future.failedFuture("JWT issuer does not match expectedIssuer"));
			return;
		}
		String tokenIssuer = issuer == null ? expectedIssuer : issuer;
		try {
			Objects.requireNonNull(mAlgorithm);

			Builder tokenBuilder = JWT.create();
			tokenBuilder.withClaim("claim", claim.toString());

			Map<String, Object> headerMap = new HashMap<>();
			String tokenId = UUID.randomUUID().toString();
			headerMap.put("alg", getAuthOptions().getAlgoritmName());
			headerMap.put("typ", "JWT");
			headerMap.put("cty", "JSON");
			headerMap.put("id", tokenId);

			tokenBuilder.withHeader(headerMap);

			tokenBuilder.withExpiresAt(Date.from(expiresAt));
			if (issuedAt != null) {
				tokenBuilder.withIssuedAt(Date.from(issuedAt));
			}
			if (tokenIssuer != null) {
				tokenBuilder.withIssuer(tokenIssuer);
			}
			String audience = getAuthOptions().getExpectedAudience();
			if (audience != null) {
				tokenBuilder.withAudience(audience);
			}

			String token = tokenBuilder.sign(mAlgorithm);

			Token resultToken = new Token();
			resultToken.setAlg(getAuthOptions().getAlgoritmName().toString());
			resultToken.setTyp("JWT");
			resultToken.setCty("JSON");
			resultToken.setId(tokenId);
			resultToken.setClaim(claim.toString().getBytes());
			resultToken.setToken(token);
			resultToken.setStatus(TokenStatus.USED);

			if (claim.getBoolean("otpToken")) {
				resultToken.setOtpToken(true);
			}
			resultToken.setExpiresAt(Date.from(expiresAt));
			if (issuedAt != null) {
				resultToken.setIssuedAt(Date.from(issuedAt));
			}
			if (tokenIssuer != null) {
				resultToken.setIssuer(tokenIssuer);
			}

			if (getAuthOptions().isManageTokens()) {
				addToken(resultToken.getMeta());
			}

			handler.handle(Future.succeededFuture(resultToken));
		} catch (Exception e) {
			getContext().logger().error(e);
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}

	}

	/**
	 * Verifies a token and applies the requested language to the returned claim and managed
	 * metadata. The signed token text remains unchanged. With managed tokens disabled,
	 * the handler receives an invalid token carrying an {@link OperationNotSupportedException} diagnostic.
	 * @param token encoded token to verify
	 * @param newClaim object carrying the requested {@code userLang}
	 * @param requestIps optional request metadata retained in the signature
	 * @param requestClient optional request metadata retained in the signature
	 * @param handler receives the updated result or an invalid token with diagnostics
	 */
	public void updateTokenClaim(String token, JsonObject newClaim, JsonArray requestIps, String requestClient,
			Handler<AsyncResult<Token>> handler) {
		try {
			if (!getAuthOptions().isManageTokens()) {
				throw new OperationNotSupportedException("updateTokenClaim requires manageTokens=true");
			}
			DecodedJWT decodedJWT = verifySignedToken(token);

			// TODO change other possible properties in the claim
			Token tokenObj = tokenFromJwt(decodedJWT);

			tokenObj.addClaimProperty("userLang", newClaim.getString("userLang"));
			getActiveTokens().query(key().in(tokenObj.getId(), revocationKey(tokenObj.getId())).end(), hndlrQ -> {

				if (hndlrQ.succeeded()) {
					try {
						Token.Meta existsToken = managedMetadata(hndlrQ.result(), tokenObj);
						if (existsToken == null) {
							addToken(tokenObj.getMeta());
						} else {
							existsToken.setUserLang(newClaim.getString("userLang"));
						}
					} catch (JWTVerificationException e) {
						handler.handle(Future.succeededFuture(Token.inValidToken(e)));
						return;
					}
					handler.handle(Future.succeededFuture(tokenObj));
				} else {
					handler.handle(Future.succeededFuture(Token.inValidToken(hndlrQ.cause())));
				}
			});

		} catch (Exception e) {
			handler.handle(Future.succeededFuture(Token.inValidToken(e)));
			return;
		}
	}

	/**
	 * Verifies the signed token and its claims, checks the client label when supplied and
	 * consults active metadata when configured. Inspect the token's validity even if the
	 * callback succeeded.
	 * @param token encoded JWT
	 * @param requestIps optional request address metadata
	 * @param requestClient client label to compare, or null to skip this comparison
	 * @param handler receives a token result or a failed outcome
	 */
	public void verifyToken(String token, JsonArray requestIps, String requestClient,
			Handler<AsyncResult<Token>> handler) {
		try {
			DecodedJWT decodedJWT;
			try {
				decodedJWT = verifySignedToken(token);
			} catch (Exception e) {
				handler.handle(Future.succeededFuture(Token.inValidToken(e)));
				return;
			}

			String claim = decodedJWT.getClaim("claim").asString();
			JsonObject claimJson = new JsonObject(claim);

			if (requestClient != null && !requestClient.equals(claimJson.getString("User-Agent"))) {
				handler.handle(
						Future.failedFuture("The token was not generated for the application that sent this request!"));
				return;
			}

			Token tokenObj = tokenFromJwt(decodedJWT);

			if (getAuthOptions().isManageTokens()) {

				try {
					getActiveTokens().query(key().in(tokenObj.getId(), revocationKey(tokenObj.getId())).end(), hndlrQ -> {

						if (hndlrQ.succeeded()) {
							Token validated;
							try {
								Token.Meta existsToken = managedMetadata(hndlrQ.result(), tokenObj);

								if (existsToken != null) {

									tokenObj.getMeta().setUserLang(existsToken.getUserLang());
									claimJson.put("userLang", existsToken.getUserLang());
									tokenObj.setClaim(claimJson.toBuffer().getBytes());

									switch (existsToken.getStatus()) {
									case CREATED: {
										existsToken.setStatus(TokenStatus.USED);
										existsToken.setUseCount(existsToken.getUseCount() + 1);
										tokenObj.setUseCount(existsToken.getUseCount() + 1);
										break;
									}
									case DELETED: {
										throw new JWTVerificationException("The Token has been deleted!");
									}
									case EXPIRED: {
										throw new TokenExpiredException("Token has been expired!");
									}
									case RENEWED: {
										throw new TokenExpiredException("Token has been renewed, only one token can be active!");
									}
									case USED: {
										if (getAuthOptions().getMaxTokenUseCount() > 0
												&& getAuthOptions().getMaxTokenUseCount() < existsToken.getUseCount()) {
											existsToken.setStatus(TokenStatus.EXPIRED);
											tokenObj.setStatus(TokenStatus.EXPIRED);
											updateToken(existsToken);
											throw new TokenExpiredException(
													"Token has expired - The maximum number of uses has been exceeded!");
										}
										existsToken.setUseCount(existsToken.getUseCount() + 1);
										tokenObj.setUseCount(existsToken.getUseCount() + 1);
										break;
									}
									default:
										throw new IllegalArgumentException("Unexpected value: " + existsToken.getStatus());
									}

									if (getAuthOptions().getOtpConfig() != null) {
										if (existsToken.getUseCount() > getAuthOptions().getOtpConfig().getOtpTokenUseCount()
												&& existsToken.isOtpToken()) {
											existsToken.setStatus(TokenStatus.EXPIRED);
											tokenObj.setStatus(TokenStatus.EXPIRED);
											updateToken(existsToken);
											throw new TokenExpiredException(
													"OTP Token has expired - The maximum number of uses has been exceeded!");
										}
									}

									updateToken(existsToken);
								} else {
									addToken(tokenObj.getMeta());
								}
								validated = tokenObj;
							} catch (RuntimeException failure) {
								validated = Token.inValidToken(failure);
							}
							handler.handle(Future.succeededFuture(validated));
						} else {
							handler.handle(Future.succeededFuture(Token.inValidToken(hndlrQ.cause())));
						}

					});

				} catch (Exception e) {
					handler.handle(Future.succeededFuture(Token.inValidToken(e)));
					return;
				}
			}else {
				handler.handle(Future.succeededFuture(tokenObj));
			}

		} catch (Exception e) {
			handler.handle(Future.succeededFuture(Token.inValidToken(e)));
		}

	}

	// Kept separate from mutable usage metadata so an in-flight verification cannot restore a token.
	private static String revocationKey(String id) {
		return "revoked:" + id;
	}

	private Token.Meta managedMetadata(EvalResult<QueueEntry<Token.Meta>> result, Token token) {
		requireExpiration(token.getExpiresAt());
		// The cache lookup can finish after verification and removal of the expired marker.
		if (Token.pastExpiry(token.getExpiresAt())) {
			throw new TokenExpiredException("Token has expired");
		}
		String id = token.getId();
		Token.Meta metadata = null;
		for (var entry : result.getEntries()) {
			Token.Meta value = entry.getValue().getValue();
			if (revocationKey(id).equals(entry.getKey()) || value.getStatus() == TokenStatus.DELETED) {
				throw new JWTVerificationException("Token has been revoked");
			}
			if (id.equals(entry.getKey())) {
				metadata = value;
			}
		}
		return metadata;
	}

	/**
	 * Records a revocation for a signed token and completes after the managed cache write.
	 * @param token token to revoke
	 * @param handler receives completion, an invalid-token error, or a cache failure
	 */
	public void revokeToken(String token, Handler<AsyncResult<Void>> handler) {
		if (!getAuthOptions().isManageTokens()) {
			handler.handle(Future.failedFuture(new OperationNotSupportedException("Token revocation requires manageTokens=true")));
			return;
		}
		try {
			Token.Meta revoked = tokenFromJwt(verifySignedToken(token)).getMeta();
			if (revoked.getId() == null || revoked.getId().isBlank()) {
				throw new JWTVerificationException("Invalid token");
			}
			revoked.setStatus(TokenStatus.DELETED);
			getActiveTokens().put(revocationKey(revoked.getId()), QueueEntry.create(System.nanoTime(), revoked))
					.onComplete(result -> handler.handle(result.succeeded()
							? Future.succeededFuture() : Future.failedFuture(result.cause())));
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	private DecodedJWT verifySignedToken(String token) {
		var verification = JWT.require(mAlgorithm);
		String issuer = getAuthOptions().getExpectedIssuer();
		if (issuer != null) {
			verification.withIssuer(issuer);
		}
		String audience = getAuthOptions().getExpectedAudience();
		if (audience != null) {
			verification.withAudience(audience);
		}
		DecodedJWT verified = verification.build().verify(token);
		requireExpiration(verified.getExpiresAt());
		return verified;
	}

	private void requireExpiration(Date expiry) {
		if (expiry != null) return;
		// A managed lookup may finish on the previous provider after an Auth reload.
		AuthOptions current = getContext() instanceof AuthContext owner ? owner.getAuthOptions() : null;
		if (getAuthOptions().isRejectTokensWithoutExpiry()
				|| (current != null && current.isRejectTokensWithoutExpiry())) {
			throw new InvalidClaimException("Token expiration is required");
		}
	}

	private Token tokenFromJwt(DecodedJWT decodedJWT) throws Exception {

		Token tokenObj = new Token();
		tokenObj.setId(decodedJWT.getHeaderClaim("id").asString());
		tokenObj.setAlg(decodedJWT.getHeaderClaim("alg").asString());
		tokenObj.setTyp(decodedJWT.getHeaderClaim("typ").asString());
		tokenObj.setCty(decodedJWT.getHeaderClaim("cty").asString());

		tokenObj.setIssuer(decodedJWT.getIssuer());
		tokenObj.setIssuedAt(decodedJWT.getIssuedAt());
		tokenObj.setExpiresAt(decodedJWT.getExpiresAt());
		if (decodedJWT.getClaims().containsKey("claim")) {
			tokenObj.setClaim(decodedJWT.getClaims().get("claim").asString().getBytes());
			tokenObj.setOtpToken(tokenObj.getClaimAsJsonObject().getBoolean("otpToken"));
		}
		return tokenObj;

	}

	@Override
	public void initProvider() throws Exception {
		try {

			Objects.requireNonNull(getAuthOptions().getAlgoritmName(), "AuthOptions algorithm can not be null!");
			if (getAuthOptions().getProviderType() == 0) {

				Objects.requireNonNull(getAuthOptions().getSslConfig(),
						"AuthOptions SslConfig cannot be null for keystore provider type!");

				KeyStore keyStore = Util.getKeyStore(getAuthOptions().getSslConfig().getKeyStoreType(),
						getAuthOptions().getSslConfig().getKeyStoreFilePath(),
						getAuthOptions().getSslConfig().getKeyStorePassword());

				mPrivateKeyEntry = (PrivateKeyEntry) keyStore
						.getEntry(getAuthOptions().getSslConfig().getKeyStoreAlias(), new KeyStore.PasswordProtection(
								getAuthOptions().getSslConfig().getKeyStorePassword().toCharArray()));

				Certificate cert = keyStore.getCertificate(getAuthOptions().getSslConfig().getKeyStoreAlias());
				mPpublicKey = cert.getPublicKey();

			} else if (getAuthOptions().getProviderType() == 1) {
				Objects.requireNonNull(getAuthOptions().getHMACSecret(),
						"AuthOptions HMACSecret cannot be null for secret provider type!");
			}

			switch (getAuthOptions().getAlgoritmName()) {
			case ES256:
				mAlgorithm = Algorithm.ECDSA256((ECPublicKey) mPpublicKey,
						(ECPrivateKey) mPrivateKeyEntry.getPrivateKey());
				break;
			case ES384:
				mAlgorithm = Algorithm.ECDSA384((ECPublicKey) mPpublicKey,
						(ECPrivateKey) mPrivateKeyEntry.getPrivateKey());
				break;
			case ES512:
				mAlgorithm = Algorithm.ECDSA512((ECPublicKey) mPpublicKey,
						(ECPrivateKey) mPrivateKeyEntry.getPrivateKey());
				break;
			case HS256:
				mAlgorithm = Algorithm.HMAC256(getAuthOptions().getHMACSecret());
				break;
			case HS384:
				mAlgorithm = Algorithm.HMAC384(getAuthOptions().getHMACSecret());
				break;
			case HS512:
				mAlgorithm = Algorithm.HMAC512(getAuthOptions().getHMACSecret());
				break;
			case RS256:
				mAlgorithm = Algorithm.RSA256((RSAPublicKey) mPpublicKey,
						(RSAPrivateKey) mPrivateKeyEntry.getPrivateKey());
				break;
			case RS384:
				mAlgorithm = Algorithm.RSA384((RSAPublicKey) mPpublicKey,
						(RSAPrivateKey) mPrivateKeyEntry.getPrivateKey());
				break;
			case RS512:
				mAlgorithm = Algorithm.RSA512((RSAPublicKey) mPpublicKey,
						(RSAPrivateKey) mPrivateKeyEntry.getPrivateKey());
				break;
			default:
				throw new IllegalArgumentException(
						"Could not find an appropriate Algoritm for the value : " + getAuthOptions().getAlgoritmName());
			}

		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}

	}

	@Override
	public void verifyToken(String token, Handler<AsyncResult<Token>> handler) {
		verifyToken(token, null, null, handler);
	}

	/**
	 * Initializes the metadata state and submits it to the active-token cache. Configured
	 * single-token handling updates older matching metadata before submission.
	 * @param token metadata to add
	 */
	public void addToken(Token.Meta token) {
		try {
			token.setStatus(TokenStatus.CREATED);
			if (getAuthOptions().isForceSingleToken()) {
				List<Entry<Object, QueueEntry<Token.Meta>>> oldTokens = getActiveTokens()
						.localQuery((k, v) -> v.getValue().getUserId().equals(token.getUserId())
								&& !v.getValue().isOtpToken() && v.getValue().getStatus() != TokenStatus.RENEWED
								&& v.getValue().getStatus() != TokenStatus.DELETED);

				for (Entry<Object, QueueEntry<Token.Meta>> entry : oldTokens) {
					if (!token.getId().equals(entry.getValue().getValue().getId())) {
						entry.getValue().getValue().setStatus(TokenStatus.RENEWED);
						updateToken(entry.getValue().getValue());
					}
				}
			}
			getActiveTokens().put(token.getId(), QueueEntry.create(System.nanoTime(), token));

		} catch (Exception e) {
			getContext().logger().error(e);
		}
	}

	/**
	 * Submits physical removal or marks a managed token as deleted.
	 * @param tokenId token identifier
	 * @param deleteManaged true to remove a managed entry, false to mark it deleted
	 */
	public void deleteToken(String tokenId, boolean deleteManaged) {
		try {
			if (getAuthOptions().isManageTokens()) {
				Meta token = getActiveTokens().get(tokenId).getValue();
				if (token != null) {
					if (deleteManaged) {
						getActiveTokens().remove(key().eq(tokenId).end());
					} else {
						token.setStatus(TokenStatus.DELETED);
						updateToken(token);
					}
				}

			} else {
				getActiveTokens().remove(key().eq(tokenId).end());
			}
		} catch (Exception e) {
			getContext().logger().error(e);
		}

	}

	/**
	 * Applies deletion to matching OTP token metadata found in the local view when management is enabled.
	 * @param userId account identifier
	 * @param deleteManaged true to remove entries, false to mark them deleted
	 */
	public void deleteOTPTokensByUserId(String userId, boolean deleteManaged) {
		try {
			if (getAuthOptions().isManageTokens()) {
				List<Entry<Object, QueueEntry<Token.Meta>>> tokens = getActiveTokens()
						.localQuery((k, v) -> v.getValue().getUserId().equals(userId) && v.getValue().isOtpToken());

				for (Entry<Object, QueueEntry<Meta>> entry : tokens) {
					if (deleteManaged) {
						getActiveTokens().remove(key().eq(entry.getValue().getValue().getId()).end());
					} else {
						entry.getValue().getValue().setStatus(TokenStatus.DELETED);
						updateToken(entry.getValue().getValue());
					}
				}

			}
		} catch (Exception e) {
			getContext().logger().error(e);
		}

	}

	/**
	 * Submits an update if the metadata is present in this node's active-token store.
	 * @param token metadata to write
	 */
	public void updateToken(Token.Meta token) {

		try {
			if (getActiveTokens().store().get(token.getId())!= null) {
				getActiveTokens().put(token.getId(), QueueEntry.create(System.nanoTime(), token));
			}
		} catch (Exception e) {
			getContext().logger().error(e);
		}

	}

	/** {@return the authentication and token settings} */
	public AuthOptions getAuthOptions() {
		return authOptions;
	}

	/**
	 * Sets the authentication and token settings.
	 *
	 * @param authOptions authentication and token settings
	 * @throws IllegalArgumentException if the replacement disables the expiration requirement
	 */
	public synchronized void setAuthOptions(AuthOptions authOptions) {
		if (this.authOptions != null && this.authOptions.isRejectTokensWithoutExpiry()
				&& (authOptions == null || !authOptions.isRejectTokensWithoutExpiry())) {
			throw new IllegalArgumentException("Cannot disable rejectTokensWithoutExpiry after cutover");
		}
		this.authOptions = authOptions;
	}

	/** {@return the active-token queue cache, or null if none was attached} */
	public QueueCache<Token.Meta> getActiveTokens() {
		return activeTokens;
	}

	/**
	 * Attaches the application-owned queue cache used by managed-token operations.
	 * @param activeTokens initialized cache
	 */
	public void setActiveTokens(QueueCache<Token.Meta> activeTokens) {
		this.activeTokens = activeTokens;
	}

}
