package com.approok.web.config;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.approok.core.Arguments;
import com.approok.core.SslConfig;
import com.approok.core.async.Handler;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntries;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.tcp.AbstractTCPServerConfig;

import io.netty.handler.codec.http.HttpVersion;

/**
 * Mutable settings for an HTTP server's listener, routing, request decoding and optional features.
 * Configure before starting the endpoint. Use size limits in bytes and supply TLS, CORS,
 * WebSocket or upload settings when the corresponding feature is in use.
 *
 * {@snippet :
 * import com.approok.web.config.HttpServerConfig;
 *
 * HttpServerConfig server = HttpServerConfig.of("127.0.0.1", 8080, "/api")
 *         .setMaxBodySize(2 * 1024 * 1024)
 *         .setRouteDrainTimeout(10_000);
 * }
 */
public class HttpServerConfig extends AbstractTCPServerConfig {

	/** Creates a HTTP server configuration with its default settings. */
	public HttpServerConfig() {
	}

	/**
	 * Default value of whether compression is supported = {@code false}
	 */
	public static final boolean DEFAULT_COMPRESSION_SUPPORTED = false;

	/**
	 * Default gzip/deflate compression level = 6 (Netty legacy)
	 */
	public static final int DEFAULT_COMPRESSION_LEVEL = 6;

	/**
	 * Default max HTTP chunk size = 8192
	 */
	public static final int DEFAULT_MAX_CHUNK_SIZE = 8192;

	/**
	 * Default max length of the initial line (e.g. {@code "GET / HTTP/1.0"}) = 4096
	 */
	public static final int DEFAULT_MAX_INITIAL_LINE_LENGTH = 4096;

	/**
	 * Default max length of all headers = 8192
	 */
	public static final int DEFAULT_MAX_HEADER_SIZE = 8192;

	/**
	 * Default value of whether 100-Continue should be handled automatically =
	 * {@code false}
	 */
	public static final boolean DEFAULT_HANDLE_100_CONTINE_AUTOMATICALLY = false;

	/**
	 * Default Application-Layer Protocol Negotiation versions = [HTTP/2,HTTP/1.1]
	 */
	public static final List<HttpVersion> DEFAULT_ALPN_VERSIONS = Collections.unmodifiableList(Arrays.asList(HttpVersion.HTTP_1_0, HttpVersion.HTTP_1_1));

	/**
	 * The default initial settings max concurrent stream for an HTTP/2 server = 100
	 */
	public static final long DEFAULT_INITIAL_SETTINGS_MAX_CONCURRENT_STREAMS = 100;

	/**
	 * Default initial buffer size for HttpObjectDecoder = 128 bytes
	 */
	public static final int DEFAULT_DECODER_INITIAL_BUFFER_SIZE = 128;

	/** Whether the standard request body handler is enabled by default. */
	public static final boolean DEFAULT_USE_DEFAULT_BODY_HANDLER = true;

	/**
	 * The default File Upload target directory == {@code uploaded_files}
	 */
	public static final String DEFAULT_FILE_UPLOAD_DIR = "uploaded_files";

	/**
	 * The default maximum allowed body size == {@code  5 * 1024 * 102}
	 */
	public static final long DEFAULT_MAX_MESSAGE_BODY_SIZE = 5 * 1024 * 1024;

	/**
	 * The default WebSocket enabled or disabled status == {@code  false}
	 */
	public static final boolean DEFAULT_WEB_SOCKET_ENABLED = false;
	
	/**
	 * The default if resource not found handle parent path == {@code  false}
	 */
	public static final boolean DEFAULT_ON_NOT_FOUND_HANDLE_PARENT_PATH= false;

	/** Default file extensions accepted by the static file handler. */
	public static final List<String> DEFAULT_ALLOWED_STATIC_FILE_TYPES = Arrays.asList("htm", "html", "js", "css", "ico", "png", "bmp", "jpg", "jpeg", "avi", "eot", "ttf", "woff2",
			"woff", "map");

	private static final long serialVersionUID = -895808477638540451L;

	/** Compression supported. */
	private boolean compressionSupported = DEFAULT_COMPRESSION_SUPPORTED;
	/** Compression level. */
	private int compressionLevel = DEFAULT_COMPRESSION_LEVEL;
	/** Maximum decoded chunk size in bytes. */
	private int maxChunkSize = DEFAULT_MAX_CHUNK_SIZE;
	/** Maximum length of the HTTP start line in bytes. */
	private int maxInitialLineLength = DEFAULT_MAX_INITIAL_LINE_LENGTH;
	/** Maximum header size in bytes. */
	private int maxHeaderSize = DEFAULT_MAX_HEADER_SIZE;
	/** Decoder initial buffer size. */
	private int decoderInitialBufferSize = DEFAULT_DECODER_INITIAL_BUFFER_SIZE;
	/** Handle100 continue automatically. */
	private boolean handle100ContinueAutomatically = DEFAULT_HANDLE_100_CONTINE_AUTOMATICALLY;
	/** Maximum request body size in bytes. */
	private long maxBodySize = DEFAULT_MAX_MESSAGE_BODY_SIZE;
	
	/** On not found handle parent path. */
	private boolean onNotFoundHandleParentPath = DEFAULT_ON_NOT_FOUND_HANDLE_PARENT_PATH;

	/** Application route prefix. */
	private String rootPath = "";
    /** Route drain timeout in milliseconds. */
    private long routeDrainTimeout = 30_000;

    /**
     * Returns the maximum wait for route withdrawal and outstanding HTTP exchanges.
     *
     * @return timeout in milliseconds
     */
    public long getRouteDrainTimeout() { return routeDrainTimeout; }
    /**
     * Sets the time allowed for route withdrawal and ongoing exchanges during reconfiguration or shutdown.
     *
     * @param timeout positive timeout in milliseconds
     * @return this configuration
     * @throws IllegalArgumentException if the timeout is nonpositive
     */
    public HttpServerConfig setRouteDrainTimeout(long timeout) {
        if (timeout <= 0) throw new IllegalArgumentException("routeDrainTimeout must be positive");
        routeDrainTimeout = timeout;
        return this;
    }

	/** CORS configuration. */
	private CorsConfig corsConfig;

	/** Default file upload directory. */
	private Path defaultFileUploadDir = Paths.get(DEFAULT_FILE_UPLOAD_DIR);
	/** Access entry. */
	private AccessEntries accessEntry = AccessEntry.any();
	/** HTTP paths. */
	private Map<String, String> httpPaths;
	private boolean confineStaticFilesToRoot;
	/** Allowed static file types. */
	private List<String> allowedStaticFileTypes = DEFAULT_ALLOWED_STATIC_FILE_TYPES;

	/** Allowed CORS headers. */
	private List<String> allowedCorsHeaders;

	/** Use default body hanlder. */
	private boolean useDefaultBodyHanlder = DEFAULT_USE_DEFAULT_BODY_HANDLER;

	/** TLS configuration. */
	private SslConfig sslConfiguration;

	/** HTTP security configuration. */
	private HttpSecurityConfig httpSecurityConfig;

	/** WebSocket enabled. */
	private boolean webSocketEnabled = DEFAULT_WEB_SOCKET_ENABLED;

	/** WebSocket configuration. */
	private HttpWebSocketConfig webSocketConfig;

	/**
	 * Creates settings for the supplied bind address with the default route prefix.
	 *
	 * @param host host or interface to bind
	 * @param port listener port
	 * @return new mutable server configuration
	 */
	public static HttpServerConfig of(String host, int port) {
		HttpServerConfig httpServerConfig = new HttpServerConfig();
		httpServerConfig.setHost(host);
		httpServerConfig.setPort(port);
		return httpServerConfig;

	}

	/**
	 * Creates settings for the supplied bind address and application route prefix.
	 *
	 * @param host host or interface to bind
	 * @param port listener port
	 * @param rootPath prefix for application routes, normally beginning with a slash
	 * @return new mutable server configuration
	 */
	public static HttpServerConfig of(String host, int port, String rootPath) {
		HttpServerConfig httpServerConfig = new HttpServerConfig();
		httpServerConfig.setHost(host);
		httpServerConfig.setPort(port);
		httpServerConfig.rootPath = rootPath;
		return httpServerConfig;
	}

	/**
	 * Decodes HTTP server settings from a JSON object.
	 *
	 * @param config object containing server settings
	 * @return decoded server configuration
	 * @throws com.approok.core.json.JsonDecodeException if configuration mapping fails
	 */
	public static HttpServerConfig of(JsonObject config) {
		HttpServerConfig httpServerConfig = Json.decodeValue(config.encode(), HttpServerConfig.class);
		return httpServerConfig;
	}

	/**
	 * Returns the application route prefix.
	 *
	 * @return prefix for routes registered on this server
	 */
	public String getRootPath() {
		return rootPath;
	}

	/**
	 * Sets the prefix used when registering application routes.
	 *
	 * @param rootPath route prefix, normally beginning with a slash
	 * @return this configuration
	 */
	public HttpServerConfig setRootPath(String rootPath) {
		this.rootPath = rootPath;
		return this;
	}

	/**
	 * Allow Cross-Origin Resource Sharing for client which specify in
	 * {@link #getCorsConfig()}
	 * <p>
	 * Default is -> <code>Any (*) </code>
	 * <p>
	 * More configuration can give via {@link #setCorsConfig(CorsConfig)}
	 * 
	 * @return for fluently coding
	 */
	@JsonIgnore
	public HttpServerConfig allowCrosOrigin() {
		this.setCorsConfig(new CorsConfig().allowOrigins(CorsConfig.DEFAULT_ALLOW_CROSS_ORIGIN_PATTERN));
		this.getCorsConfig().allow(true);
		return this;
	}

	/**
	 * Get File Upload location
	 *
	 * @return the default file upload directory
	 */
	public Path getDefaultFileUploadDir() {
		return defaultFileUploadDir;
	}

	/**
	 * Set File Upload location
	 *
	 * @param defaultFileUploadDir new default file upload directory
	 * @return for fluently coding
	 */
	public HttpServerConfig setDefaultFileUploadDir(Path defaultFileUploadDir) {
		this.defaultFileUploadDir = defaultFileUploadDir;
		return this;
	}

	/**
	 * Is default request body handler using
	 *
	 * @return whether use default body hanlder is set
	 */
	public boolean isUseDefaultBodyHanlder() {
		return useDefaultBodyHanlder;
	}

	/**
	 * Selects whether the server installs its standard request body handler.
	 * @param useDefaultBodyHanlder true to enable the standard handler
	 */
	public void setUseDefaultBodyHanlder(boolean useDefaultBodyHanlder) {
		this.useDefaultBodyHanlder = useDefaultBodyHanlder;
	}

	/**
	 * Tests whether compression supported is set.
	 *
	 * @return {@code true} if the server supports gzip/deflate compression
	 */
	public boolean isCompressionSupported() {
		return compressionSupported;
	}

	/**
	 * Set whether the server should support gzip/deflate compression (serving
	 * compressed responses to clients advertising support for them with
	 * Accept-Encoding header)
	 *
	 * @param compressionSupported {@code true} to enable compression support
	 * @return for fluently coding
	 */
	public HttpServerConfig setCompressionSupported(boolean compressionSupported) {
		this.compressionSupported = compressionSupported;
		return this;
	}

	/**
	 * Returns the compression level.
	 *
	 *
	 * @return the server gzip/deflate 'compression level' to be used in responses
	 *         when client and server support is turned on
	 */
	public int getCompressionLevel() {
		return this.compressionLevel;
	}

	/**
	 * This method allows to set the compression level to be used in http1.x/2
	 * response bodies when compression support is turned on (@see
	 * setCompressionSupported) and the client advertises to support
	 * {@code deflate/gzip} compression in the {@code Accept-Encoding} header
	 *
	 * default value is : 6 (Netty legacy)
	 *
	 * The compression level determines how much the data is compressed on a scale
	 * from 1 to 9, where '9' is trying to achieve the maximum compression ratio
	 * while '1' instead is giving priority to speed instead of compression ratio
	 * using some algorithm optimizations and skipping pedantic loops that usually
	 * gives just little improvements
	 *
	 * While one can think that best value is always the maximum compression ratio,
	 * there's a trade-off to consider: the most compressed level requires the most
	 * computational work to compress/decompress data, e.g. more dictionary lookups
	 * and loops.
	 *
	 * E.g. you have it set fairly high on a high-volume website, you may experience
	 * performance degradation and latency on resource serving due to CPU overload,
	 * and, however - as the computational work is required also client side while
	 * decompressing - setting an higher compression level can result in an overall
	 * higher page load time especially nowadays when many clients are handled
	 * mobile devices with a low CPU profile.
	 *
	 * see also: http://www.gzip.org/algorithm.txt
	 *
	 * @param compressionLevel integer 1-9, 1 means use fastest algorithm, 9 slower
	 *                         algorithm but better compression ratio
	 * @return for fluently coding
	 */
	public HttpServerConfig setCompressionLevel(int compressionLevel) {
		this.compressionLevel = compressionLevel;
		return this;
	}

	/**
	 * Sets the HTTP decoder chunk size.
	 * @param maxChunkSize maximum chunk size in bytes
	 * @return this server configuration
	 */
	public HttpServerConfig setMaxChunkSize(int maxChunkSize) {
		this.maxChunkSize = maxChunkSize;
		return this;
	}

	/** {@return the configured HTTP decoder chunk size in bytes} */
	public int getMaxChunkSize() {
		return maxChunkSize;
	}

	/**
	 * Gets the maximum length of the initial line for HTTP/1.x
	 * 
	 * @return the maximum length of the initial line for HTTP/1.x (e.g.
	 *         {@code "GET / HTTP/1.0"})
	 */
	public int getMaxInitialLineLength() {
		return maxInitialLineLength;
	}

	/**
	 * Set the maximum length of the initial line for HTTP/1.x (e.g.
	 * {@code "GET / HTTP/1.0"})
	 *
	 * @param maxInitialLineLength the new maximum initial length
	 * @return for fluently coding
	 */
	public HttpServerConfig setMaxInitialLineLength(int maxInitialLineLength) {
		this.maxInitialLineLength = maxInitialLineLength;
		return this;
	}

	/**
	 * Gets the maximum length of all headers for HTTP/1.x .
	 * 
	 * @return Returns the maximum length of all headers for HTTP/1.x
	 */
	public int getMaxHeaderSize() {
		return maxHeaderSize;
	}

	/**
	 * Set the maximum length of all headers for HTTP/1.x .
	 *
	 * @param maxHeaderSize the new maximum length
	 * @return for fluently coding
	 */
	public HttpServerConfig setMaxHeaderSize(int maxHeaderSize) {
		this.maxHeaderSize = maxHeaderSize;
		return this;
	}

	/**
	 * Returns the decoder initial buffer size.
	 *
	 * @return the initial buffer size for the HTTP decoder
	 */
	public int getDecoderInitialBufferSize() {
		return decoderInitialBufferSize;
	}

	/**
	 * Set the initial buffer size for the HTTP decoder
	 * 
	 * @param decoderInitialBufferSize the initial size
	 * @return for fluently coding
	 */
	public HttpServerConfig setDecoderInitialBufferSize(int decoderInitialBufferSize) {
		Arguments.check(decoderInitialBufferSize > 0, "initialBufferSizeHttpDecoder must be > 0");
		this.decoderInitialBufferSize = decoderInitialBufferSize;
		return this;
	}

	/**
	 * Tests whether handle100 continue automatically is set.
	 *
	 * @return whether 100 Continue should be handled automatically
	 */
	public boolean isHandle100ContinueAutomatically() {
		return handle100ContinueAutomatically;
	}

	/**
	 * Set whether 100 Continue should be handled automatically
	 * 
	 * @param handle100ContinueAutomatically {@code true} if it should be handled
	 *                                       automatically
	 * @return for fluently coding
	 */
	public HttpServerConfig setHandle100ContinueAutomatically(boolean handle100ContinueAutomatically) {
		this.handle100ContinueAutomatically = handle100ContinueAutomatically;
		return this;
	}

	/**
	 * Returns the access entry.
	 *
	 *
	 * @return the access entry
	 */
	public AccessEntries getAccessEntry() {
		if (this.accessEntry == null) {
			accessEntry = accessEntry.addHosts(AccessEntry.DEFAULT_HTTP_ACCESS_ENTRIES_HOSTS.split(","));
		}
		return accessEntry;
	}

	/**
	 * Sets the access entry.
	 *
	 *
	 * @param accessEntry new access entry
	 * @return for fluently coding
	 */
	public HttpServerConfig withAccessEntry(AccessEntries accessEntry) {
		this.accessEntry = accessEntry;
		return this;
	}

	/**
	 * Get Configuration for Cross-Origin Resource Sharing (CORS).
	 * 
	 * @return {@link CorsConfig}
	 */
	public CorsConfig getCorsConfig() {
		if (corsConfig == null) {
			corsConfig = new CorsConfig();
		}

		return corsConfig;
	}

	/**
	 * Sets the cross-origin resource sharing configuration.
	 * @param corsConfig CORS settings
	 */
	public void setCorsConfig(CorsConfig corsConfig) {
		this.corsConfig = corsConfig;
	}

	/** {@return configured extensions served by the static file handler} */
	public List<String> getAllowedStaticFileTypes() {
		return allowedStaticFileTypes;
	}

	/**
	 * Selects which file extensions the static file handler can serve.
	 * @param allowedStaticFileTypes permitted extensions
	 */
	public void setAllowedStaticFileTypes(List<String> allowedStaticFileTypes) {
		this.allowedStaticFileTypes = allowedStaticFileTypes;
	}

	/**
	 * Returns whether static routes are confined to the real path of their configured root.
	 * This policy defaults to disabled for compatibility with existing mounts.
	 *
	 * @return whether root confinement is enabled
	 */
	@JsonInclude(JsonInclude.Include.NON_DEFAULT)
	public boolean isConfineStaticFilesToRoot() {
		return confineStaticFilesToRoot;
	}

	/**
	 * Enables real-path checks for static files and directory indexes on this listener.
	 *
	 * @param confineStaticFilesToRoot whether to require the file to stay inside its mount
	 */
	public void setConfineStaticFilesToRoot(boolean confineStaticFilesToRoot) {
		this.confineStaticFilesToRoot = confineStaticFilesToRoot;
	}

	/** {@return the configured HTTP path mappings for static content} */
	public Map<String, String> getHttpPaths() {
		return httpPaths;
	}

	/**
	 * Stores the HTTP path mappings.
	 * @param httpPaths path mappings for static content
	 */
	public void setHttpPaths(Map<String, String> httpPaths) {
		this.httpPaths = httpPaths;
	}

	/**
	 * Returns the allowed set of Request Headers.
	 *
	 * The header names returned from this method will be used to set the CORS
	 * 'Access-Control-Allow-Headers' response header.
	 *
	 * @return {@code Set<String>} of strings that represent the allowed Request
	 *         Headers.
	 */
	public List<String> allowedCorsHeaders() {
		return allowedCorsHeaders;
	}

	/**
	 * Sets the list used for the CORS allowed-request-headers setting.
	 * @param headers allowed header names
	 */
	public void allowedCorsHeaders(List<String> headers) {
		this.allowedCorsHeaders = headers;
	}

	/**
	 * Get operation max body size
	 *
	 * @return the maximum request body size in bytes
	 */
	public long getMaxBodySize() {
		return maxBodySize;
	}

	/**
	 * Sets the limit consulted when aggregating an inbound request body.
	 *
	 * @param maxBodySize maximum body size in bytes
	 * @return this configuration
	 */
	public HttpServerConfig setMaxBodySize(long maxBodySize) {
		this.maxBodySize = maxBodySize;
		return this;
	}

	@Override
	public HttpServerConfig setPort(int port) {
		return (HttpServerConfig) super.setPort(port);
	}

	@Override
	public HttpServerConfig setHost(String host) {
		return (HttpServerConfig) super.setHost(host);
	}

	/** {@return the TLS configuration} */
	public SslConfig getSslConfiguration() {
		return sslConfiguration;
	}

	/**
	 * Sets the TLS configuration.
	 *
	 * @param sslConfiguration new TLS configuration
	 * @return this HTTP server configuration
	 */
	public HttpServerConfig setSslConfiguration(SslConfig sslConfiguration) {
		this.sslConfiguration = sslConfiguration;
		this.setKeyStoreConfig(sslConfiguration.getKeyStoreConfig());
		return this;

	}

	/** {@return the HTTP security configuration} */
	public HttpSecurityConfig getHttpSecurityConfig() {
		if (httpSecurityConfig == null) {
			this.httpSecurityConfig = new HttpSecurityConfig();
		}
		return httpSecurityConfig;
	}

	/**
	 * Sets the HTTP security configuration.
	 *
	 * @param httpSecurityConfig HTTP security configuration
	 * @return this HTTP server configuration
	 */
	public HttpServerConfig withHttpSecurityConfig(HttpSecurityConfig httpSecurityConfig) {
		this.httpSecurityConfig = httpSecurityConfig;
		return this;
	}

	/**
	 * Gets websocket is enabled
	 *
	 * @return whether WebSocket enabled is set
	 */
	public boolean isWebSocketEnabled() {
		return webSocketEnabled;
	}

	/**
	 * Enable or disable websocket
	 *
	 * @param webSocketEnabled new WebSocket enabled
	 */
	public void setWebSocketEnabled(boolean webSocketEnabled) {
		this.webSocketEnabled = webSocketEnabled;
	}

	/**
	 * Gets web socket configuration
	 *
	 * @return the WebSocket configuration
	 */
	public HttpWebSocketConfig getWebSocketConfig() {
		return webSocketConfig;
	}

	/**
	 * Sets web socket configuration
	 *
	 * @param webSocketConfig new WebSocket configuration
	 * @return this HTTP server configuration
	 */
	public HttpServerConfig setWebSocketConfig(HttpWebSocketConfig webSocketConfig) {
		this.webSocketConfig = webSocketConfig;
		return this;
	}

	/**
	 * Gets if resource not found handle parent path  is enabled
	 * <p>
	 * Default : false
	 * @return whether on not found handle parent path is set
	 */
	public boolean isOnNotFoundHandleParentPath() {
		return onNotFoundHandleParentPath;
	}

	/**
	 * Controls whether route fallback can use the parent path.
	 * @param onNotFoundHandleParentPath true to enable parent-path fallback
	 */
	public void setOnNotFoundHandleParentPath(boolean onNotFoundHandleParentPath) {
		this.onNotFoundHandleParentPath = onNotFoundHandleParentPath;
	}

}
