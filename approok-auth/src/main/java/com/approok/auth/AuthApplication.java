package com.approok.auth;

import java.security.KeyPair;
import java.security.KeyStore;
import java.security.KeyStore.PrivateKeyEntry;
import java.security.cert.Certificate;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.QueueCacheConfig;
import com.approok.cache.SystemCache;
import com.approok.cache.query.expr.Q;
import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.eventbus.Consumer;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;
import com.approok.security.AbstractJWTAuthProvider;
import com.approok.security.AuthContext;
import com.approok.security.AuthOptions;
import com.approok.security.Captcha;
import com.approok.security.Cipher;
import com.approok.security.CipherOptions;
import com.approok.security.Token;
import com.approok.security.captcha.CaptchaProvider;
import com.approok.security.captcha.DefaultImageCaptchaProviderImpl;
import com.approok.security.type.CaptchaType;
import com.approok.security.user.UserRepository;
import com.approok.security.utils.Util;
import com.approok.web.app.RestAPIApplication;

/**
 * REST service for login, token verification and additional login checks. Configure
 * signing and cipher settings before deploying. During startup the application
 * installs controllers and registers an event bus validation consumer.
 */
public class AuthApplication extends RestAPIApplication implements AuthContext {

	private static final long serialVersionUID = -3408818854266846933L;
	/** Authentication and token settings. */
	private volatile AuthOptions authOptions;
	/** Cipher options. */
	private CipherOptions cipherOptions;
	/** Auth provider. */
	private volatile AbstractJWTAuthProvider authProvider;
	private transient volatile Consumer sessionValidator;
	private transient boolean revocationCleanupScheduled;
	/** Captcha provider. */
	private CaptchaProvider captchaProvider;
	/** Captcha type. */
	private CaptchaType captchaType = CaptchaType.WILABS_IMAGE;
	/** Cipher. */
	private Cipher cipher;
	/** User repository. */
	private UserRepository userRepository;
	/** Auth application spi. */
	private AuthApplicationSPI authApplicationSPI;

	/**
	 * Creates an auth application with the given service name and runtime settings.
	 * @param name application name
	 * @param config AppRook runtime settings
	 */
	public AuthApplication(String name, AppRookConfig config) {
		this(name, AppRookConfig.toLegacy(config));
	}

	/**
	 * Creates the application with legacy runtime settings.
	 *
	 * @param name application name
	 * @param wiLabsConfig runtime settings
	 * @deprecated use {@link #AuthApplication(String, AppRookConfig)}
	 */
	@Deprecated
	public AuthApplication(String name, WiLabsConfig wiLabsConfig) {
		super(name, wiLabsConfig);
	}

	/**
	 * Deploys the web application and initializes authentication services.
	 * @param <T> deployment result type expected by the caller
	 * @param handler receives the deployed application or a startup failure
	 */
	@SuppressWarnings("unchecked")
	@Override
	public <T extends WiApplication> void deploy(Handler<AsyncResult<T>> handler) {
		super.deploy(handlerSuper -> {
			if (handlerSuper.succeeded()) {
				var authResult = closeHistoryOnFailedDeploy(handler);
				try {
					initAuthService();
					if (getUserRepository() != null) {
						getUserRepository().setContext(this);
					}
				} catch (Exception e) {
					authResult.handle(Future.failedFuture(e));
					return;
				}
				authResult.handle(Future.succeededFuture((T) this));

			} else {
				handler.handle(Future.failedFuture(handlerSuper.cause()));
			}
		});

	}

	@Override
	public void runConfiguration(JsonObject config, Handler<AsyncResult<Boolean>> handler) {
		boolean changed;
		try {
			changed = reloadAuthOptions(config);
		} catch (Exception failure) {
			handler.handle(Future.failedFuture(failure));
			return;
		}
		handler.handle(Future.succeededFuture(changed));
	}

	private boolean ownsSessionValidator() {
		var current = sessionValidator;
		return current != null && eventBus().matchesSessionAddress(current.getTopic())
				&& eventBus().getLocalConsumers().keySet().stream().anyMatch(registered -> registered == current);
	}

	private boolean reloadAuthOptions(JsonObject config) throws Exception {
		JsonObject auth = config.getJsonObject("auth");
		if (auth == null || !auth.containsKey("authOptions")) {
			return false;
		}
		if (config.containsKey("endPointConfiguration")) {
			JsonObject requested = config.getJsonObject("endPointConfiguration");
			var current = new JsonObject(Json.encode(getEndPointConfig())).toMap();
			if (requested == null || !current.equals(new JsonObject(requested.encode()).toMap())) {
				throw new UnsupportedOperationException("Changing the HTTP endpoint together with auth settings is unsupported");
			}
		}
		AuthOptions options = AuthOptions.of(auth.getJsonObject("authOptions"));
		requireCompatibleExpiry(options);
		requireValidationAddress(options);
		var provider = AbstractJWTAuthProvider.create(this, options, getUserRepository());
		CipherOptions settings = getCipherOptions();
		// Startup tolerates legacy initialization failures. A reload must leave the
		// working provider and its validator untouched unless preparation succeeds.
		Cipher candidate = usesExplicitTransformation(settings) ? prepareCipher(options, settings)
				: loadCipher(options, false).init(settings, false);
		if (candidate == null) {
			throw new IllegalStateException("Could not initialize the legacy cipher for Auth reload");
		}
		activateAuthService(provider, candidate);
		return true;
	}

	@Override
	protected void prepareRoutes(Handler<AsyncResult<RouteConfiguration>> handler) {
		CipherOptions options = getCipherOptions();
		if (usesExplicitTransformation(options)) {
			try {
				setCipher(prepareCipher(requireAuthOptions(getAuthOptions()), options));
			} catch (Exception failure) {
				handler.handle(Future.failedFuture(failure));
				return;
			}
		}
		super.prepareRoutes(handler);
	}

	private void initAuthService() throws Exception {
		AuthOptions options = requireAuthOptions(getAuthOptions());
		requireValidationAddress(options);
		var provider = AbstractJWTAuthProvider.create(this, options, getUserRepository());
		if (!ownsSessionValidator()) installAuthControllers();
		activateAuthService(provider, null);
	}

	private void installAuthControllers() {
		addRestController(new ControllerAuth());
		addRestController(new ControllerAuthAdmin());
		addRestController(new ControllerAuthOTP());
	}

	private void requireValidationAddress(AuthOptions options) {
		if (!eventBus().matchesSessionAddress(options.getTokenValidationAddress())) {
			throw new IllegalArgumentException("Auth validation address does not match EventBus session validation");
		}
	}

	private synchronized void activateAuthService(AbstractJWTAuthProvider provider, Cipher candidate) {
		AuthOptions options = provider.getAuthOptions();
		requireValidationAddress(options);
		logger().info(getName() + " Auth Provider initializing..");
		var previous = sessionValidator;
		var previousOptions = authOptions;
		var previousProvider = authProvider;
		var previousCipher = cipher;
		String topic = options.getTokenValidationAddress();
		// The registered handler looks up the active provider on every delivery.
		boolean reuse = ownsSessionValidator() && Objects.equals(previous.getTopic(), topic);
		var next = reuse ? previous : eventBus().consumer(topic, this::validateToken);
		try {
			setAuthOptions(options);
			setAuthProvider(provider);
			if (candidate != null) {
				setCipher(candidate);
			} else if (!usesExplicitTransformation(getCipherOptions())) {
				initLegacyCipher(options);
			}
			initCaches();
		} catch (RuntimeException failure) {
			authOptions = previousOptions;
			authProvider = previousProvider;
			cipher = previousCipher;
			if (!reuse) eventBus().removeConsumerRegistration(next);
			throw failure;
		}
		sessionValidator = next;
		if (!reuse && previous != null) eventBus().removeConsumerRegistration(previous);
		logger().info(getName() + " Auth Provider initialized");
	}

	private static AuthOptions requireAuthOptions(AuthOptions options) throws Exception {
		if (options == null) {
			throw new Exception("Auth Options must be set for Auth Appliaction");
		}
		return options;
	}

	private void initCaches() {
		if (authOptions.isManageTokens()) {

			QueueCacheConfig< Token.Meta> cacheConfig = new QueueCacheConfig< Token.Meta>(
					SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_MANAGED_TOKENS);
			cacheConfig.setCacheGroup(CacheGroup.nodeType(NodeType.AuthApp));
			cacheConfig.setMaxSize(-1);

			caching().createOrGetQueueCache(cacheConfig, hnlrQc -> {
				getAuthProvider().setActiveTokens(hnlrQc);
				logger().info(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_MANAGED_TOKENS + " -> initialized.");
			});
			// Activation is synchronized. Keep one context-owned task across provider reloads.
			if (!revocationCleanupScheduled) {
				long interval = TimeUnit.MINUTES.toMillis(1);
				periodic(ignored -> runOnWorker(tick -> removeExpiredRevocations()), interval, interval);
				revocationCleanupScheduled = true;
			}
		}

		CacheConfig< Captcha> cacheConfigCaptcha = new CacheConfig< Captcha>(
				SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_CAPTCHA);
		cacheConfigCaptcha.setCacheGroup(CacheGroup.nodeType(NodeType.AuthApp));

		caching().createOrGetCache(cacheConfigCaptcha, hnlrCache -> {
			switch (getCaptchaType()) {
			case GOOGLE_RECAPTCHA:
				break;
			case WILABS_IMAGE:
				captchaProvider = new DefaultImageCaptchaProviderImpl(this);
				break;
			default:
				throw new IllegalArgumentException("Unexpected CaptchaType: " + getCaptchaType());
			}
			logger().info(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_CAPTCHA + " -> initialized.");
		});

		CacheConfig< String> cacheConfigOtp = new CacheConfig< String>(
				SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_OTP);
		cacheConfigOtp.setCacheGroup(CacheGroup.nodeType(NodeType.AuthApp));
		caching().createOrGetCache(cacheConfigOtp, hnlrCache -> {
			logger().info(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_OTP + " -> initialized.");
		});
	}

	private void removeExpiredRevocations() {
		var tokens = caching().getCache(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_MANAGED_TOKENS);
		if (tokens == null || !id().equals(tokens.getPrimaryNodeId())) return;

		// Evaluate the current entry at each store, including after a retry or primary change.
		tokens.remove(Q.and(Q.key().startsWith("revoked:", true), Q.val("value.expiredRevocation").eq(true)).end())
				.onFailure(error -> logger().warn("Managed token cleanup failed. Will retry on the next pass."));
	}

	private static boolean usesExplicitTransformation(CipherOptions options) {
		return options != null && options.isUseConfiguredTransformation();
	}

	private static Cipher prepareCipher(AuthOptions signing, CipherOptions options) throws Exception {
		return loadCipher(signing, true).init(options, false);
	}

	private void initLegacyCipher(AuthOptions signing) {
		try {
			Cipher legacy = loadCipher(signing, false);
			setCipher(legacy);
			legacy.init(getCipherOptions(), false);
		} catch (Exception failure) {
			failure.printStackTrace();
		}
	}

	private static Cipher loadCipher(AuthOptions signing, boolean includeCertificate) throws Exception {
		Objects.requireNonNull(signing.getAlgoritmName(), "AuthOptions algorithm can not be null!");
		var ssl = Objects.requireNonNull(signing.getSslConfig(), "AuthOptions SslConfig cannot be null for keystore provider type!");
		KeyStore keyStore = Util.getKeyStore(ssl.getKeyStoreType(), ssl.getKeyStoreFilePath(), ssl.getKeyStorePassword());
		PrivateKeyEntry privateKeyEntry = (PrivateKeyEntry) keyStore.getEntry(ssl.getKeyStoreAlias(),
				new KeyStore.PasswordProtection(ssl.getKeyStorePassword().toCharArray()));
		Certificate cert = keyStore.getCertificate(ssl.getKeyStoreAlias());
		Cipher candidate = new Cipher(new KeyPair(cert.getPublicKey(), privateKeyEntry.getPrivateKey()));
		return includeCertificate ? candidate.setCertificate(cert) : candidate;
	}

	/**
	 * Validate the token
	 * <p>
	 * The request must be include fields above as a json object:
	 * <p>
	 * clientHost, User-Agent, token, path
	 * 
	 * @param request
	 */
	private void validateToken(EventBusMessage request) {

		JsonArray clientHost = request.getBodyAsJsonObject().getJsonArray("clientHost");
		String userAgent = request.getBodyAsJsonObject().getString("User-Agent");
		String token = request.getBodyAsJsonObject().getString("token");

		getAuthProvider().verifyToken(token, clientHost, userAgent, handlerValidate -> {
			if (handlerValidate.succeeded()) {

				if (getAuthApplicationSPI() != null) {
					validateWithSpi(handlerValidate.result(), hndlrSpiVld -> {
						if (hndlrSpiVld.succeeded()) {
							replyValidateTokenRequest(request, hndlrSpiVld.result());
						} else {
							request.replyFail(hndlrSpiVld.cause());
						}
					});
				} else {
					replyValidateTokenRequest(request, handlerValidate.result());
				}
			} else {
				request.replyFail(handlerValidate.cause());
			}
		});
	}

	// The SPI observes rejections, but cannot turn a rejected credential into a valid session.
	void validateWithSpi(Token verified, Handler<AsyncResult<Token>> handler) {
		boolean valid = verified.isValid();
		boolean hasExpiry = verified.getExpiresAt() != null;
		getAuthApplicationSPI().tokenValidated(verified, valid, result -> {
			if (result.failed()) {
				handler.handle(result);
				return;
			}
			Token candidate = result.result();
			if (candidate == null) {
				handler.handle(Future.failedFuture("Invalid token"));
				return;
			}
			boolean missingExpiry = getAuthOptions().isRejectTokensWithoutExpiry()
					&& (!hasExpiry || candidate.getExpiresAt() == null);
			if (candidate.isValid() && (!valid || missingExpiry)) {
				handler.handle(Future.failedFuture("Invalid token"));
				return;
			}
			handler.handle(result);
		});
	}

	private void replyValidateTokenRequest(EventBusMessage request, Token token) {
		if (token.isValid()) {

			if (token.getClaimAsJsonObject() != null
					&& token.isOtpToken()) {

				String[] pathPart = request.getBodyAsJsonObject().getString("path").split("/");
				if (!pathPart[1].equals(getEndPointConfig().getRootPath().replace("/", ""))
						|| !pathPart[2].startsWith("otp")) {
					request.replyFail(new Throwable("OTP token can not use for the other actions!"));
				} else {
					request.replySuccess(token.toJson());
				}

			} else {
				request.replySuccess(token.toJson());
			}
		} else {
			request.replySuccess(token.toJson());
		}
	}

	/** {@return the user repository} */
	public UserRepository getUserRepository() {
		return this.userRepository;
	}

	/**
	 * Attaches the repository to this application and its active provider. The provider
	 * must already be initialized.
	 * @param userRepository repository supplying user records
	 */
	public void setUserRepository(UserRepository userRepository) {
		userRepository.setContext(this);
		this.userRepository = userRepository;
		getAuthProvider().setUserRepository(userRepository);
	}

	@Override
	public AuthOptions getAuthOptions() {
		return authOptions;
	}

	@Override
	public CipherOptions getCipherOptions() {
		return cipherOptions;
	}

	@Override
	public Cipher getCipher() {
		return cipher;
	}

	@Override
	public AbstractJWTAuthProvider getAuthProvider() {
		return authProvider;
	}

	@Override
	public CaptchaProvider getCaptchaProvider() {
		return captchaProvider;
	}

	/**
	 * Sets the auth provider.
	 *
	 * @param authProvider new auth provider
	 */
	public synchronized void setAuthProvider(AbstractJWTAuthProvider authProvider) {
		requireCompatibleExpiry(authProvider == null ? null : authProvider.getAuthOptions());
		this.authProvider = authProvider;
	}

	/**
	 * Replaces the provider, transferring active-token settings from an existing provider
	 * and initializing the replacement before assignment.
	 * @param authProvider provider to install
	 * @throws Exception if provider initialization fails
	 */
	public void changeAuthProvider(AbstractJWTAuthProvider authProvider) throws Exception {
		try {
			if (getAuthProvider() != null) {
				authProvider.setActiveTokens(getAuthProvider().getActiveTokens());
				authProvider.setAuthOptions(getAuthOptions());
				if (authProvider.getContext() == null) {
					authProvider.setContext(this);
				}

				authProvider.initProvider();

			}

			setAuthProvider(authProvider);
		} catch (Exception e) {
			throw e;
		}
	}

	/**
	 * Stores authentication settings read when initializing the auth service.
	 * @param authOptions signing settings and login policy
	 */
	public synchronized void setAuthOptions(AuthOptions authOptions) {
		requireCompatibleExpiry(authOptions);
		this.authOptions = authOptions;
	}

	private void requireCompatibleExpiry(AuthOptions next) {
		if (next != null && next.isRejectTokensWithoutExpiry()) return;
		var provider = authProvider;
		AuthOptions current = provider == null ? null : provider.getAuthOptions();
		AuthOptions configured = authOptions;
		if ((configured != null && configured.isRejectTokensWithoutExpiry())
				|| (current != null && current.isRejectTokensWithoutExpiry())) {
			throw new IllegalArgumentException("Cannot disable rejectTokensWithoutExpiry after cutover");
		}
	}

	/**
	 * Stores cipher settings read during startup.
	 * @param cipherOptions cipher configuration
	 */
	public void setCipherOptions(CipherOptions cipherOptions) {
		this.cipherOptions = cipherOptions;
	}

	/**
	 * Sets the cipher.
	 *
	 * @param cipher new cipher
	 */
	public void setCipher(Cipher cipher) {
		this.cipher = cipher;
	}

	/** {@return the captcha type} */
	public CaptchaType getCaptchaType() {
		return captchaType;
	}

	/**
	 * Sets the captcha type.
	 *
	 * @param captchaType new captcha type
	 */
	public void setCaptchaType(CaptchaType captchaType) {
		this.captchaType = captchaType;
	}

	/** {@return the auth application spi} */
	public AuthApplicationSPI getAuthApplicationSPI() {
		return authApplicationSPI;
	}

	/**
	 * Sets the auth application spi.
	 *
	 * @param authApplicationSPI new auth application spi
	 */
	public void setAuthApplicationSPI(AuthApplicationSPI authApplicationSPI) {
		this.authApplicationSPI = authApplicationSPI;
	}

	@Override
	public NodeType nodeType() {
		return NodeType.AuthApp;
	}
}
