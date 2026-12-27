package com.approok.security.user;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.AppRookUUID;
import com.approok.security.SecureObject;

/**
 * Mutable user record shared by the repository and authentication flow. Profile objects
 * and the login-attempt counter are exposed through the corresponding accessors.
 */
public abstract class AbstractUser implements User {

	/** Creates an user with default field values. */
	public AbstractUser() {
	}

	private String id;

	private String userName;

	private String lang = Locale.getDefault().toLanguageTag();

	private volatile SecureObject password;

	private SecureObject otpKey;

	private JsonObject attributes;

	private JsonArray permissions;

	private AtomicInteger wrongLoginAttempts = new AtomicInteger(0);

	private String tenantId;

	/**
	 * Loads a user with either a plaintext bootstrap password or a stored passwordVerifier.
	 * The source must include a numeric attempt count.
	 * @param jsonObject object containing the user fields
	 */
	public synchronized void initFromJson(JsonObject jsonObject) {
		if (jsonObject.containsKey("password") == jsonObject.containsKey("passwordVerifier")) {
			throw new IllegalArgumentException("Supply exactly one of password and passwordVerifier");
		}
		AtomicInteger attempts = new AtomicInteger(jsonObject.getInteger("wrongLoginAttempts"));
		JsonObject profile = jsonObject.getJsonObject("attributes");
		JsonArray grants = jsonObject.getJsonArray("permissions");
		SecureObject verifier = jsonObject.containsKey("passwordVerifier")
				? SecureObject.fromPasswordVerifier(jsonObject.getString("passwordVerifier"))
				: SecureObject.pbkdf2(jsonObject.getString("password"));

		this.id = jsonObject.getString("id", AppRookUUID.randomUUID().toString());
		this.userName = jsonObject.getString("userName");
		this.lang = jsonObject.getString("lang");
		this.password = verifier;
		this.attributes = profile;
		this.permissions = grants;
		this.wrongLoginAttempts = attempts;
		this.tenantId = jsonObject.getString("tenantId");
	}

	@Override
	public String getId() {
		return this.id;
	}

	@Override
	public String getUserName() {
		return this.userName;
	}

	@Override
	public SecureObject getPassword() {
		return this.password;
	}

	@Override
	public JsonObject getAttributes() {
		return this.attributes;
	}

	public void setId(String id) {
		this.id = id;
	}

	public void setUserName(String userName) {
		this.userName = userName;
	}

	public void setAttributes(JsonObject attributes) {
		this.attributes = attributes;
	}

	@Override
	public JsonArray getPermissions() {
		return permissions;
	}

	public void setPermissions(JsonArray permissions) {
		this.permissions = permissions;
	}

	public synchronized void setPassword(SecureObject password) {
		this.password = password;
	}

	@Override
	public SecureObject getOtpKey() {
		return otpKey;
	}

	@Override
	public void setOtpKey(SecureObject otpKey) {
		this.otpKey = otpKey;
	}

	@Override
	public AtomicInteger getWrongLoginAttempts() {
		return wrongLoginAttempts;
	}

	@Override
	public String getLang() {
		return lang;
	}

	@Override
	public void setLang(String lang) {
		this.lang = lang;
	}

	@Override
	public String getTenantId() {
		return tenantId;
	}

	@Override
	public void setTenantId(String tenantId) {
		this.tenantId = tenantId;
	}

	@Override
	public void setWrongLoginAttempts(AtomicInteger wrongLoginAttempts) {
		this.wrongLoginAttempts = wrongLoginAttempts;

	}

}
