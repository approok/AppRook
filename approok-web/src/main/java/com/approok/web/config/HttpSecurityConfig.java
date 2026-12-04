package com.approok.web.config;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.approok.core.defaults.SystemDefaults;
import com.approok.core.type.AuthType;

/**
 * HTTP authentication and authorization settings. Configure the authentication type
 * and provider or validation address used by request handling before startup.
 */
public class HttpSecurityConfig implements Serializable {

	/** Creates a HTTP security configuration with its default settings. */
	public HttpSecurityConfig() {
	}

	private static final long serialVersionUID = -3648618356357528558L;

	/** Default HTTP security filter regex. */
	protected static final String DEFAULT_HTTP_SECURITY_FILTER_REGEX = "/\\<script((\\\\s+\\\\w+(\\\\s\\*=\\\\s\\*(?:\"(.)\\*?\"|'(.)\\*?'|\\";

	/** Default security headers. */
	protected static final String DEFAULT_SECURITY_HEADERS = "/\\<script((\\\\s+\\\\w+(\\\\s\\*=\\\\s\\*(?:\"(.)\\*?\"|'(.)\\*?'|\\";

	/** Xss filter enabled. */
	private boolean xssFilterEnabled = true;

	/** Header xss filters. */
	private String[] headerXssFilters;
	/** Body xss filters. */
	private String[] bodyXssFilters;
	/** URL xss filters. */
	private String[] urlXssFilters;

	/** Header xss patterns. */
	protected List<Pattern> mHeaderXssPatterns;
	/** URL xss patterns. */
	protected List<Pattern> mUrlXssPatterns;
	/** Body xss patterns. */
	protected List<Pattern> mBodyXssPatterns;

	
	/** Auth type. */
	private AuthType authType =AuthType.TOKEN;

	/**
	 * OAuth verification settings for protected routes on this listener.
	 */
	private OAuthResourceServerConfig oauthResourceServer;
	
	/** Auth token validation announce address. */
	private String authTokenValidationAnnounceAddress = SystemDefaults.DEFAULT_SERVICE_AUTH_VALIDATE_ANNOUNCE_ADDRESS;
	
	
	/**
	 * Custom Headers to check trusted application before token authentication
	 */
	private Map<String, List<String>> authHeaders;
	
	/** Blocked message. */
	private String blockedMessage = "The content is denied!";

	/** Auth header message. */
	private String authHeaderMessage = "You are not authorized to perform this operation! (Header check failed)";

	/** {@return the optional OAuth policy for this REST endpoint} */
	public OAuthResourceServerConfig getOauthResourceServer() {
		return oauthResourceServer;
	}

	/**
	 * Sets the opt-in OAuth policy before the endpoint starts.
	 *
	 * @param oauthResourceServer the settings for validating OAuth access tokens on this listener
	 */
	public void setOauthResourceServer(OAuthResourceServerConfig oauthResourceServer) {
		this.oauthResourceServer = oauthResourceServer;
	}

	/** {@return the blocked message} */
	public String getBlockedMessage() {
		return blockedMessage;
	}

	/**
	 * Sets the blocked message.
	 *
	 * @param blockedMessage new blocked message
	 */
	public void setBlockedMessage(String blockedMessage) {
		this.blockedMessage = blockedMessage;
	}

	/** {@return the header xss filters} */
	public String[] getHeaderXssFilters() {
		return headerXssFilters;
	}

	/**
	 * Sets the header xss filters.
	 *
	 * @param headerXssFilters new header xss filters
	 */
	public void setHeaderXssFilters(String[] headerXssFilters) {
		this.headerXssFilters = headerXssFilters;
	}

	/** {@return the body xss filters} */
	public String[] getBodyXssFilters() {
		return bodyXssFilters;
	}

	/**
	 * Sets the body xss filters.
	 *
	 * @param bodyXssFilters new body xss filters
	 */
	public void setBodyXssFilters(String[] bodyXssFilters) {
		this.bodyXssFilters = bodyXssFilters;
	}

	/** {@return the URL xss filters} */
	public String[] getUrlXssFilters() {
		return urlXssFilters;
	}

	/**
	 * Sets the URL xss filters.
	 *
	 * @param urlXssFilters new URL xss filters
	 */
	public void setUrlXssFilters(String[] urlXssFilters) {
		this.urlXssFilters = urlXssFilters;
	}

	/** {@return the URL xss patterns} */
	public List<Pattern> getUrlXssPatterns() {
		if (mUrlXssPatterns == null) {
			mUrlXssPatterns = getXssPatterns(urlXssFilters);
		}
		return mUrlXssPatterns;
	}

	/** {@return the header xss patterns} */
	public List<Pattern> getHeaderXssPatterns() {
		if (mHeaderXssPatterns == null) {
			mHeaderXssPatterns = getXssPatterns(headerXssFilters);
		}
		return mHeaderXssPatterns;

	}

	/** {@return the body xss patterns} */
	public List<Pattern> getBodyXssPatterns() {
		if (mBodyXssPatterns == null) {
			mBodyXssPatterns = getXssPatterns(bodyXssFilters);
		}
		return mBodyXssPatterns;
	}

	private List<Pattern> getXssPatterns(String[] filters) {

		List<Object[]> ret = new ArrayList<Object[]>();

		// load default xss filters
		if (filters == null) {
			ret.add(new Object[] { "<(no)?script[^>]*>.*?</(no)?script>", Pattern.CASE_INSENSITIVE });
			ret.add(new Object[] { "</script>", Pattern.CASE_INSENSITIVE });
			ret.add(new Object[] { "<script(.*?)>", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.DOTALL });
			ret.add(new Object[] { "eval\\((.*?)\\)", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.DOTALL });
			ret.add(new Object[] { "expression\\((.*?)\\)", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.DOTALL });
			ret.add(new Object[] { "(javascript:|vbscript:|view-source:)", Pattern.CASE_INSENSITIVE });
			ret.add(new Object[] { "<(\"[^\"]*\"|\'[^\']*\'|[^\'\">])>", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.DOTALL });
			ret.add(new Object[] { "(window\\.location|window\\.|\\.location|document\\.cookie|document\\.|alert\\(.*?\\)|window\\.open\\()",
					Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.DOTALL });
			ret.add(new Object[] {
					"<+\\s*\\w*\\s*(oncontrolselect|oncopy|oncut|ondataavailable|ondatasetchanged|ondatasetcomplete|ondblclick|ondeactivate|ondrag|ondragend|ondragenter|ondragleave|ondragover|ondragstart|ondrop|onerror=|onerroupdate|onfilterchange|onfinish|onfocus|onfocusin|onfocusout|onhelp|onkeydown|onkeypress|onkeyup|onlayoutcomplete|onload|onlosecapture|onmousedown|onmouseenter|onmouseleave|onmousemove|onmousout|onmouseover|onmouseup|onmousewheel|onmove|onmoveend|onmovestart|onabort|onactivate|onafterprint|onafterupdate|onbefore|onbeforeactivate|onbeforecopy|onbeforecut|onbeforedeactivate|onbeforeeditocus|onbeforepaste|onbeforeprint|onbeforeunload|onbeforeupdate|onblur|onbounce|oncellchange|onchange|onclick|oncontextmenu|onpaste|onpropertychange|onreadystatechange|onreset|onresize|onresizend|onresizestart|onrowenter|onrowexit|onrowsdelete|onrowsinserted|onscroll|onselect|onselectionchange|onselectstart|onstart|onstop|onsubmit|onunload)+\\s*=+",
					Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.DOTALL });

		} else {
			for (String filter : filters) {
				ret.add(new Object[] { filter, Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.DOTALL });
			}
		}

		List<Pattern> patterns = new ArrayList<Pattern>();
		String regex = null;
		Integer flag = null;
		int arrLength = 0;
		for (Object[] arr : ret) {
			arrLength = arr.length;
			for (int i = 0; i < arrLength; i++) {
				regex = (String) arr[0];
				flag = (Integer) arr[1];
				patterns.add(Pattern.compile(regex, flag));
			}
		}

		return patterns;
	}

	/** {@return whether xss filter enabled is set} */
	public boolean isXssFilterEnabled() {
		return xssFilterEnabled;
	}

	/**
	 * Sets the xss filter enabled.
	 *
	 * @param xssFilterEnabled new xss filter enabled
	 */
	public void setXssFilterEnabled(boolean xssFilterEnabled) {
		this.xssFilterEnabled = xssFilterEnabled;
	}

	/**
	 * Get AuthHeaders
	 *
	 * AuthHeaders is checked for validate trusted client application before the
	 * request send to the target router
	 *
	 * @return the auth headers
	 */
	public Map<String, List<String>> getAuthHeaders() {
		return authHeaders;
	}

	/**
	 * Set AuthHeaders
	 *
	 * AuthHeaders is checked for validate trusted client application before the
	 * request send to the target router
	 *
	 * @param authHeaders {@link Map<String,String>}
	 * @return this for fluently coding
	 */
	public HttpSecurityConfig setAuthHeaders(Map<String, List<String>> authHeaders) {
		this.authHeaders = authHeaders;
		return this;
	}

	/** {@return the auth header message} */
	public String getAuthHeaderMessage() {
		return authHeaderMessage;
	}

	/**
	 * Sets the auth header message.
	 *
	 * @param authHeaderMessage new auth header message
	 * @return this HTTP security configuration
	 */
	public HttpSecurityConfig setAuthHeaderMessage(String authHeaderMessage) {
		this.authHeaderMessage = authHeaderMessage;
		return this;
	}

	/** {@return the auth type} */
	public AuthType getAuthType() {
		return authType;
	}

	/**
	 * Sets the auth type.
	 *
	 * @param authType new auth type
	 */
	public void setAuthType(AuthType authType) {
		this.authType = authType;
	}

	/** {@return the auth token validation announce address} */
	public String getAuthTokenValidationAnnounceAddress() {
		return authTokenValidationAnnounceAddress;
	}

	/**
	 * Sets the auth token validation announce address.
	 *
	 * @param authTokenValidationAnnounceAddress new auth token validation announce address
	 */
	public void setAuthTokenValidationAnnounceAddress(String authTokenValidationAnnounceAddress) {
		this.authTokenValidationAnnounceAddress = authTokenValidationAnnounceAddress;
	}

}
