package com.approok.security;

import java.io.Serializable;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.security.type.TokenStatus;

/**
 * Carries token text, decoded application claims and validation diagnostics. Setters
 * update the local representation. Use the provider to establish signature validity.
 * Inspect {@link #isValid()} to distinguish rejected tokens returned by verification.
 */
public class Token implements Serializable {

	/** Creates a token holder for later assignment of its status and claims. */
	public Token() {
	}

	private static final long serialVersionUID = 723197225479549944L;
	/** Token. */
	private String token;
	/** Status. */
	private TokenStatus status;

	/** Identifier. */
	private String id;
	/** Alg. */
	private String alg;
	/** Typ. */
	private String typ;
	/** Cty. */
	private String cty;

	/** Issuer. */
	private String issuer;
	/** Expires at. */
	private Date expiresAt;
	/** Issued at. */
	private Date issuedAt;

	/** Count of token uses. */
	private long useCount = 0;

	/** Claim. */
	private byte[] claim;

	/** Valid. */
	private boolean valid = true;

	/** Exception type. */
	private Class<?> exceptionType;
	/** Exception message. */
	private String exceptionMessage;

	/** OTP token. */
	private boolean otpToken = false;

	/**
	 * Encodes validation metadata, claim and optional timestamps. Times are epoch milliseconds.
	 * @return the token result as JSON
	 */
	public JsonObject toJson() {

		JsonObject jsonObject = new JsonObject();
		JsonObject jsonObjectHeader = new JsonObject();
		try {

			jsonObject.put("valid", isValid());
			if (isValid()) {
				jsonObjectHeader.put("id", getId());
				jsonObjectHeader.put("alg", getAlg());
				jsonObjectHeader.put("typ", getTyp());
				jsonObjectHeader.put("cty", getCty());
				jsonObject.put("header", jsonObjectHeader);

				JsonObject jsonObjectFeature = new JsonObject();
				jsonObjectFeature.put("issuer", getIssuer());
				jsonObjectFeature.put("expiresAt",
						getExpiresAt() == null ? null : getExpiresAt().toInstant().toEpochMilli());
				jsonObjectFeature.put("issuedAt",
						getIssuedAt() == null ? null : getIssuedAt().toInstant().toEpochMilli());
				jsonObject.put("feature", jsonObjectFeature);

				jsonObject.put("claim", getClaim());
				return jsonObject;
			} else {
				jsonObject.put("exceptionType", exceptionType);
				jsonObject.put("exceptionMessage", exceptionMessage);
				return jsonObject;
			}
		} catch (Exception e) {
			jsonObject.put("valid", false);
			jsonObject.put("exceptionType", e.getClass());
			jsonObject.put("exceptionMessage", e.getMessage());
			return jsonObject;
		}

	}

	/**
	 * Reads the JSON result representation without verifying a signature.
	 * @param object JSON validation response from a trusted service
	 * @return parsed token result, or null after a conversion failure
	 */
	@SuppressWarnings("unchecked")
	public static Token fromJson(JsonObject object) {

		try {
			Token token = new Token();
			token.setValid(object.getBoolean("valid"));
			if (object.getBoolean("valid")) {
				token.setId(object.getJsonObject("header").getString("id"));
				token.setAlg(object.getJsonObject("header").getString("alg"));
				token.setTyp(object.getJsonObject("header").getString("typ"));
				token.setCty(object.getJsonObject("header").getString("cty"));
				token.setIssuer(object.getJsonObject("feature").getString("issuer"));
				token.setExpiresAt(new Date(object.getJsonObject("feature").getLong("expiresAt")));
				token.setIssuedAt(new Date(object.getJsonObject("feature").getLong("issuedAt")));
				token.setClaim(
						new JsonObject((LinkedHashMap<String, Object>) object.getValue("claim")).toBuffer().getBytes());

			} else {
				token.setExceptionType(object.getString("exceptionType") == null ? null
						: Class.forName(object.getString("exceptionType")));
				token.setExceptionMessage(object.getString("exceptionMessage"));
			}

			return token;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}

	}

	/**
	 * Creates an invalid result containing the failure type and message.
	 * @param <T> failure type
	 * @param exception non-null validation failure
	 * @return invalid token result
	 */
	public static <T extends Throwable> Token inValidToken(T exception) {

		Token token = new Token();
		token.setExceptionType(exception.getClass());
		token.setExceptionMessage(exception.getMessage());
		token.setValid(false);
		return token;

	}
	
	/**
	 * Updates the local JSON claim bytes. The original signed token is unaffected.
	 * @param key claim property name
	 * @param value serializable property value
	 * @throws Exception if reading or updating the JSON claim fails
	 */
	public void addClaimProperty(String key,Serializable value)throws Exception {
		JsonObject claim= getClaimAsJsonObject();
		claim.put(key, value);
		setClaim(claim.toBuffer().getBytes());
	
	}
	
	

	/** Sets the local status to used and increments the local use count. */
	public void use() {
		this.setStatus(TokenStatus.USED);
		this.setUseCount(getUseCount() + 1);
	}

	/** {@return the token} */
	public String getToken() {
		return token;
	}

	/**
	 * Sets the token.
	 *
	 * @param token new token
	 */
	public void setToken(String token) {
		this.token = token;
	}

	/** {@return the status} */
	public TokenStatus getStatus() {
		return status;
	}

	/**
	 * Sets the status.
	 *
	 * @param status new status
	 */
	public void setStatus(TokenStatus status) {
		this.status = status;
	}

	/** {@return the identifier} */
	public String getId() {
		return id;
	}

	/**
	 * Sets the identifier.
	 *
	 * @param id identifier
	 */
	public void setId(String id) {
		this.id = id;
	}

	/** {@return the alg} */
	public String getAlg() {
		return alg;
	}

	/**
	 * Sets the alg.
	 *
	 * @param alg new alg
	 */
	public void setAlg(String alg) {
		this.alg = alg;
	}

	/** {@return the typ} */
	public String getTyp() {
		return typ;
	}

	/**
	 * Sets the typ.
	 *
	 * @param typ new typ
	 */
	public void setTyp(String typ) {
		this.typ = typ;
	}

	/** {@return the cty} */
	public String getCty() {
		return cty;
	}

	/**
	 * Sets the cty.
	 *
	 * @param cty new cty
	 */
	public void setCty(String cty) {
		this.cty = cty;
	}

	/** {@return the issuer} */
	public String getIssuer() {
		return issuer;
	}

	/**
	 * Sets the issuer.
	 *
	 * @param issuer new issuer
	 */
	public void setIssuer(String issuer) {
		this.issuer = issuer;
	}

	/** {@return the expires at} */
	public Date getExpiresAt() {
		return expiresAt;
	}

	/**
	 * Sets the expires at.
	 *
	 * @param expiresAt new expires at
	 */
	public void setExpiresAt(Date expiresAt) {
		this.expiresAt = expiresAt;
	}

	/** {@return the issued at} */
	public Date getIssuedAt() {
		return issuedAt;
	}

	/**
	 * Sets the issued at.
	 *
	 * @param issuedAt new issued at
	 */
	public void setIssuedAt(Date issuedAt) {
		this.issuedAt = issuedAt;
	}

	/** {@return the claim} */
	public byte[] getClaim() {
		return claim;
	}

	/**
	 * Sets the claim.
	 *
	 * @param claim new claim
	 */
	public void setClaim(byte[] claim) {
		this.claim = claim;
	}

	/** {@return the count of token uses} */
	public long getUseCount() {
		return useCount;
	}

	/**
	 * Sets the count of token uses.
	 *
	 * @param useCount count of token uses
	 */
	public void setUseCount(long useCount) {
		this.useCount = useCount;
	}

	/** {@return whether this token is valid} */
	public boolean isValid() {
		return valid;
	}

	/**
	 * Sets the valid.
	 *
	 * @param valid new valid
	 */
	public void setValid(boolean valid) {
		this.valid = valid;
	}

	/** {@return the exception type} */
	public Class<?> getExceptionType() {
		return exceptionType;
	}

	/**
	 * Sets the exception type.
	 *
	 * @param exceptionType new exception type
	 */
	public void setExceptionType(Class<?> exceptionType) {
		this.exceptionType = exceptionType;
	}

	/** {@return the exception message} */
	public String getExceptionMessage() {
		return exceptionMessage;
	}

	/**
	 * Sets the exception message.
	 *
	 * @param exceptionMessage new exception message
	 */
	public void setExceptionMessage(String exceptionMessage) {
		this.exceptionMessage = exceptionMessage;
	}

	/** {@return the application claim decoded as JSON} */
	@JsonIgnore
	public JsonObject getClaimAsJsonObject() {
		return Buffer.buffer(claim).toJsonObject();
	}

	/** {@return whether OTP token is set} */
	public boolean isOtpToken() {
		return otpToken;
	}

	/**
	 * Sets the OTP token.
	 *
	 * @param otpToken new OTP token
	 */
	public void setOtpToken(boolean otpToken) {
		this.otpToken = otpToken;
	}

	@Override
	public String toString() {
		StringBuilder builder = new StringBuilder();

		builder.append("[id=")
				.append(getId())
				.append(", issuer=")
				.append(issuer)
				.append(", issuedAt=")
				.append(issuedAt + ", expiresAt=")
				.append(expiresAt)
				.append(", useCount=")
				.append(useCount)
				.append(", isValid=")
				.append(isValid())
				.append(", exceptionMessage=")
				.append(exceptionMessage)
				.append("]");

		return builder.toString();
	}

	// Keep the entire signed expiration second. A legacy token may have no expiration.
	static boolean pastExpiry(Date expiration) {
		return expiration != null && expiration.toInstant().getEpochSecond() < Instant.now().getEpochSecond();
	}

	/** {@return the management metadata derived from this token and its application claim} */
	public Meta getMeta() {
		Meta meta = new Meta();
		meta.setId(id);
		meta.setAlg(alg);
		meta.setCty(cty);
		meta.setTyp(typ);
		meta.setIssuer(issuer);
		meta.setIssuedAt(issuedAt);
		meta.setExpiresAt(expiresAt);
		meta.setUseCount(useCount);
		meta.setValid(valid);
		meta.setOtpToken(otpToken);
		JsonObject claim = Buffer.buffer(getClaim()).toJsonObject();
		meta.setUserName(claim.getString("userName"));
		meta.setUserId(claim.getString("userId"));
		meta.setUserLang(claim.getString("userLang"));
		meta.setUserAgent(claim.getString("User-Agent"));
		return meta;
	}

	/**
	 * Serializable management metadata stored separately from the JWT. The active-token
	 * cache uses it to track state, identity and usage.
	 */
	public static class Meta implements Serializable {

		/** Creates a token with default field values. */
		public Meta() {
		}
		private static final long serialVersionUID = 1L;

		/** Status. */
		private TokenStatus status;
		/** User name. */
		private String userName;
		/** User ID. */
		private String userId;
		/** User lang. */
		private String userLang;
		/** Identifier. */
		private String id;
		/** Alg. */
		private String alg;
		/** Typ. */
		private String typ;
		/** Cty. */
		private String cty;

		/** Issuer. */
		private String issuer;
		/** Expires at. */
		private Date expiresAt;
		/** Issued at. */
		private Date issuedAt;
		/** User agent. */
		private String userAgent;

		/** Count of token uses. */
		private long useCount = 0;

		/** Valid. */
		private boolean valid = true;

		/** OTP token. */
		private boolean otpToken = false;

		// Read by the managed cache's removal predicate, never serialized as token state.
		@JsonIgnore
		boolean isExpiredRevocation() {
			return status == TokenStatus.DELETED && pastExpiry(expiresAt);
		}

		/** {@return the status} */
		public TokenStatus getStatus() {
			return status;
		}

		/**
		 * Sets the status.
		 *
		 * @param status new status
		 */
		public void setStatus(TokenStatus status) {
			this.status = status;
		}

		/** {@return the identifier} */
		public String getId() {
			return id;
		}

		/**
		 * Sets the identifier.
		 *
		 * @param id identifier
		 */
		public void setId(String id) {
			this.id = id;
		}

		/** {@return the alg} */
		public String getAlg() {
			return alg;
		}

		/**
		 * Sets the alg.
		 *
		 * @param alg new alg
		 */
		public void setAlg(String alg) {
			this.alg = alg;
		}

		/** {@return the typ} */
		public String getTyp() {
			return typ;
		}

		/**
		 * Sets the typ.
		 *
		 * @param typ new typ
		 */
		public void setTyp(String typ) {
			this.typ = typ;
		}

		/** {@return the cty} */
		public String getCty() {
			return cty;
		}

		/**
		 * Sets the cty.
		 *
		 * @param cty new cty
		 */
		public void setCty(String cty) {
			this.cty = cty;
		}

		/** {@return the issuer} */
		public String getIssuer() {
			return issuer;
		}

		/**
		 * Sets the issuer.
		 *
		 * @param issuer new issuer
		 */
		public void setIssuer(String issuer) {
			this.issuer = issuer;
		}

		/** {@return the expires at} */
		public Date getExpiresAt() {
			return expiresAt;
		}

		/**
		 * Sets the expires at.
		 *
		 * @param expiresAt new expires at
		 */
		public void setExpiresAt(Date expiresAt) {
			this.expiresAt = expiresAt;
		}

		/** {@return the issued at} */
		public Date getIssuedAt() {
			return issuedAt;
		}

		/**
		 * Sets the issued at.
		 *
		 * @param issuedAt new issued at
		 */
		public void setIssuedAt(Date issuedAt) {
			this.issuedAt = issuedAt;
		}

		/** {@return the count of token uses} */
		public long getUseCount() {
			return useCount;
		}

		/**
		 * Sets the count of token uses.
		 *
		 * @param useCount count of token uses
		 */
		public void setUseCount(long useCount) {
			this.useCount = useCount;
		}

		/** {@return whether this meta is valid} */
		public boolean isValid() {
			return valid;
		}

		/**
		 * Sets the valid.
		 *
		 * @param valid new valid
		 */
		public void setValid(boolean valid) {
			this.valid = valid;
		}

		/** {@return whether OTP token is set} */
		public boolean isOtpToken() {
			return otpToken;
		}

		/**
		 * Sets the OTP token.
		 *
		 * @param otpToken new OTP token
		 */
		public void setOtpToken(boolean otpToken) {
			this.otpToken = otpToken;
		}

		/** {@return the user name} */
		public String getUserName() {
			return userName;
		}

		/**
		 * Sets the user name.
		 *
		 * @param userName user name
		 */
		public void setUserName(String userName) {
			this.userName = userName;
		}

		/** {@return the user ID} */
		public String getUserId() {
			return userId;
		}

		/**
		 * Sets the user ID.
		 *
		 * @param userId new user ID
		 */
		public void setUserId(String userId) {
			this.userId = userId;
		}

		/** {@return the user agent} */
		public String getUserAgent() {
			return userAgent;
		}

		/**
		 * Sets the user agent.
		 *
		 * @param userAgent new user agent
		 */
		public void setUserAgent(String userAgent) {
			this.userAgent = userAgent;
		}

		/** {@return the user lang} */
		public String getUserLang() {
			return userLang;
		}

		/**
		 * Sets the user lang.
		 *
		 * @param userLang new user lang
		 */
		public void setUserLang(String userLang) {
			this.userLang = userLang;
		}

	}

}
