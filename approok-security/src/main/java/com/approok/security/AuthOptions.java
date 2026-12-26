package com.approok.security;

import java.io.Serializable;
import java.time.temporal.ChronoUnit;

import com.approok.core.defaults.SystemDefaults;
import com.approok.core.SslConfig;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.security.captcha.CaptchaConfig;
import com.approok.security.type.Algorithms;

/**
 * Mutable JWT initialization options. Pick a signing source with one of the factories,
 * then configure token handling and the event bus address before creating the provider.
 */
public class AuthOptions implements Serializable {

	private static final long serialVersionUID = -8060308007734107823L;

	/** Default token life time unit. */
	protected final ChronoUnit DEFAULT_TOKEN_LIFE_TIME_UNIT = ChronoUnit.DAYS;

	/** Default token life time. */
	protected final long DEFAULT_TOKEN_LIFE_TIME = 1;

	/** TLS configuration. */
	private SslConfig sslConfig;

	/** Algorithm name. */
	private Algorithms algorithmName;

	/** Hmac secret. */
	private String HMACSecret;

	private String expectedIssuer;
	private String expectedAudience;
	private volatile boolean rejectTokensWithoutExpiry;

	/**
	 * Provider type : 0: KeyStore, 1:Secret
	 */
	private int providerType;

	/** Manage tokens. */
	private boolean manageTokens = false;

	/** Maximum token use count. */
	private long maxTokenUseCount = 0;

	/** Token validation address. */
	private String tokenValidationAddress = SystemDefaults.DEFAULT_SERVICE_AUTH_VALIDATE_ANNOUNCE_ADDRESS;

	/** Token life time. */
	private long tokenLifeTime = DEFAULT_TOKEN_LIFE_TIME;

	/** Token life time unit. */
	private ChronoUnit tokenLifeTimeUnit = DEFAULT_TOKEN_LIFE_TIME_UNIT;

	/** Force single token. */
	private boolean forceSingleToken = false;

	/** OTP configuration. */
	private OTPConfig otpConfig = null;

	/** Captcha configuration. */
	private CaptchaConfig captchaConfig = null;

	/** Creates unconfigured signing options with a lifetime of one day. */
	public AuthOptions() {

	}

	/**
	 * Decodes the JSON fields into a new configuration. Use a matching signing source and algorithm.
	 * The JSON boolean {@code rejectTokensWithoutExpiry} defaults to {@code false} when
	 * omitted. See {@link #setRejectTokensWithoutExpiry(boolean)} for the cutover procedure.
	 * @param options JWT configuration fields
	 * @return decoded mutable options
	 * @throws IllegalArgumentException if {@code rejectTokensWithoutExpiry} is present
	 *         with a non-boolean value
	 */
	public static AuthOptions of(JsonObject options) {
		if (options.containsKey("rejectTokensWithoutExpiry")
				&& !(options.getValue("rejectTokensWithoutExpiry") instanceof Boolean)) {
			throw new IllegalArgumentException("rejectTokensWithoutExpiry must be a boolean");
		}
		return Json.decodeValue(options.encode(), AuthOptions.class);
	}

	/**
	 * {@return whether verification requires a signed expiration on legacy tokens}
	 * @see #setRejectTokensWithoutExpiry(boolean)
	 */
	public boolean isRejectTokensWithoutExpiry() {
		return rejectTokensWithoutExpiry;
	}

	/**
	 * Enables rejection of previously issued tokens without a signed expiration.
	 * This setting defaults to {@code false}. Upgrade every validator before setting
	 * it to {@code true} on each validator. After the cutover, users whose existing
	 * sessions have no signed expiration must sign in again. Issuance always requires
	 * a signed expiration.
	 * @param enabled true to require expiration, false for pre-cutover compatibility
	 * @throws IllegalArgumentException if an enabled requirement would be disabled
	 */
	public synchronized void setRejectTokensWithoutExpiry(boolean enabled) {
		if (rejectTokensWithoutExpiry && !enabled) {
			throw new IllegalArgumentException("Cannot disable rejectTokensWithoutExpiry after cutover");
		}
		rejectTokensWithoutExpiry = enabled;
	}

	/** {@return the issuer to require on general JWTs, or null to leave issuer validation unconfigured} */
	public String getExpectedIssuer() {
		return expectedIssuer;
	}

	/**
	 * Sets the issuer required during JWT verification and used for issuance when no issuer is supplied.
	 * @param issuer nonblank issuer, or null to clear the requirement
	 */
	public void setExpectedIssuer(String issuer) {
		expectedIssuer = optionalClaimValue(issuer, "expectedIssuer");
	}

	/** {@return the audience to require on general JWTs, or null to leave audience validation unconfigured} */
	public String getExpectedAudience() {
		return expectedAudience;
	}

	/**
	 * Sets the audience used for JWT issuance and required during verification.
	 * @param audience nonblank audience, or null to clear the requirement
	 */
	public void setExpectedAudience(String audience) {
		expectedAudience = optionalClaimValue(audience, "expectedAudience");
	}

	private static String optionalClaimValue(String value, String option) {
		if (value != null && value.isBlank()) {
			throw new IllegalArgumentException(option + " must not be blank");
		}
		return value;
	}

	/**
	 * Selects a private key entry plus its certificate for asymmetric signing.
	 * @param sslConfig key store path, type, password and alias
	 * @param algorithm signing algorithm compatible with the key
	 * @param manageTokens whether to track issued tokens in the active cache
	 * @param maxTokenUseCount configured usage threshold, with zero disabling the general threshold
	 * @return the configured options
	 */
	public static AuthOptions keyStoreAuthOptions(SslConfig sslConfig, Algorithms algorithm, boolean manageTokens, long maxTokenUseCount) {

		AuthOptions authOptions = new AuthOptions();
		authOptions.sslConfig = sslConfig;
		authOptions.algorithmName = algorithm;
		authOptions.providerType = 0;
		authOptions.maxTokenUseCount = maxTokenUseCount;
		authOptions.manageTokens = manageTokens;
		return authOptions;
	}

	/**
	 * Selects a caller-supplied HMAC signing secret.
	 * @param secret secret loaded from trusted application configuration
	 * @param algorithm HMAC algorithm
	 * @param manageTokens whether to track issued tokens in the active cache
	 * @param maxTokenUseCount configured usage threshold, with zero disabling the general threshold
	 * @return the configured options
	 */
	public static AuthOptions secretAuothOptions(String secret, Algorithms algorithm, boolean manageTokens, long maxTokenUseCount) {
		AuthOptions authOptions = new AuthOptions();
		authOptions.HMACSecret = secret;
		authOptions.algorithmName = algorithm;
		authOptions.manageTokens = manageTokens;
		authOptions.maxTokenUseCount = maxTokenUseCount;
		authOptions.setProviderType(1);
		return authOptions;
	}

	/**
	 * Creates HMAC options with managed token tracking disabled.
	 * @param secret secret loaded from trusted application configuration
	 * @param algorithm HMAC algorithm
	 * @return the configured options
	 */
	public static AuthOptions secretAuothOptions(String secret, Algorithms algorithm) {
		return AuthOptions.secretAuothOptions(secret, algorithm, false, 0);
	}

	/** {@return the algorithm name} */
	public Algorithms getAlgoritmName() {
		return algorithmName;
	}

	/**
	 * Sets the algorithm name.
	 *
	 * @param algoritmName new algorithm name
	 */
	public void setAlgoritmName(Algorithms algoritmName) {
		this.algorithmName = algoritmName;
	}

	/** {@return the hmac secret} */
	public String getHMACSecret() {
		return HMACSecret;
	}

	/**
	 * Sets the hmac secret.
	 *
	 * @param hMACSecret new hmac secret
	 */
	public void setHMACSecret(String hMACSecret) {
		HMACSecret = hMACSecret;
	}

	/** {@return the provider type} */
	public int getProviderType() {
		return providerType;
	}

	/**
	 * Sets the provider type.
	 *
	 * @param providerType new provider type
	 */
	protected void setProviderType(int providerType) {
		this.providerType = providerType;
	}

	/** {@return whether manage tokens is set} */
	public boolean isManageTokens() {
		return manageTokens;
	}

	/**
	 * Sets the manage tokens.
	 *
	 * @param manageTokens new manage tokens
	 */
	public void setManageTokens(boolean manageTokens) {
		this.manageTokens = manageTokens;
	}

	/** {@return the maximum token use count} */
	public long getMaxTokenUseCount() {
		return maxTokenUseCount;
	}

	/**
	 * Sets the maximum token use count.
	 *
	 * @param maxTokenUseCount new maximum token use count
	 */
	public void setMaxTokenUseCount(long maxTokenUseCount) {
		this.maxTokenUseCount = maxTokenUseCount;
	}

	/** {@return the token validation address} */
	public String getTokenValidationAddress() {
		return tokenValidationAddress;
	}

	/**
	 * Sets the event bus address used by applications to coordinate validation.
	 * @param tokenValidationAddress address shared by the validation service and its clients
	 */
	public void setTokenValidationAddress(String tokenValidationAddress) {
		this.tokenValidationAddress = tokenValidationAddress;
	}

	/** {@return the TLS configuration} */
	public SslConfig getSslConfig() {
		return sslConfig;
	}

	/**
	 * Sets the TLS configuration.
	 *
	 * @param sslConfig new TLS configuration
	 */
	public void setSslConfig(SslConfig sslConfig) {
		this.sslConfig = sslConfig;
	}

	/** {@return the configured lifetime quantity in {@link #getTokenLifeTimeUnit()}} */
	public long getTokenLifeTime() {
		return tokenLifeTime;
	}

	/**
	 * Sets the lifetime quantity for callers that derive an expiry from these options.
	 * @param tokenLifeTime lifetime quantity in the configured unit
	 */
	public void setTokenLifeTime(long tokenLifeTime) {
		this.tokenLifeTime = tokenLifeTime;
	}

	/** {@return the unit used for the configured token lifetime} */
	public ChronoUnit getTokenLifeTimeUnit() {
		return tokenLifeTimeUnit;
	}

	/**
	 * Sets the unit used with the lifetime quantity.
	 * @param tokenLifeTimeUnit time unit used by the caller calculating expiration
	 */
	public void setTokenLifeTimeUnit(ChronoUnit tokenLifeTimeUnit) {
		this.tokenLifeTimeUnit = tokenLifeTimeUnit;
	}

	/** {@return whether force single token is set} */
	public boolean isForceSingleToken() {
		return forceSingleToken;
	}

	/**
	 * Sets the force single token.
	 *
	 * @param forceSingleToken new force single token
	 */
	public void setForceSingleToken(boolean forceSingleToken) {
		this.forceSingleToken = forceSingleToken;
	}

	/** {@return the OTP configuration} */
	public OTPConfig getOtpConfig() {
		return otpConfig;
	}

	/**
	 * Sets the OTP configuration.
	 *
	 * @param otpConfig new OTP configuration
	 */
	public void setOtpConfig(OTPConfig otpConfig) {
		this.otpConfig = otpConfig;
	}

	/** {@return the captcha configuration} */
	public CaptchaConfig getCaptchaConfig() {
		return captchaConfig;
	}

	/**
	 * Sets the captcha configuration.
	 *
	 * @param captchaConfig new captcha configuration
	 */
	public void setCaptchaConfig(CaptchaConfig captchaConfig) {
		this.captchaConfig = captchaConfig;
	}

}
