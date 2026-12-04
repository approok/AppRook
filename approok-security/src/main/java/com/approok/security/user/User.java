package com.approok.security.user;

import java.util.concurrent.atomic.AtomicInteger;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.security.SecureObject;

/**
 * Credential and profile record supplied by a user repository. An authentication
 * provider reads the username and password representation from this contract.
 * @author muharrem ugurelli
 */
public interface User {

	/** {@return the identifier} */
	public String getId();

	/**
	 * Sets the identifier.
	 *
	 * @param id identifier
	 */
	public void setId(String id);

	/** {@return the user name} */
	public String getUserName();

	/**
	 * Sets the user name.
	 *
	 * @param userName user name
	 */
	public void setUserName(String userName);

	/**
	 * Returns the credential representation used to check login input.
	 *
	 * @return stored password verifier
	 */
	public SecureObject getPassword();

	/**
	 * Assigns the credential representation used for password comparison.
	 *
	 * @param password password verifier to store
	 */
	public void setPassword(SecureObject password);

	/** {@return the attributes} */
	public JsonObject getAttributes();

	/**
	 * Sets the attributes.
	 *
	 * @param attributes new attributes
	 */
	public void setAttributes(JsonObject attributes);

	/** {@return the permissions} */
	public JsonArray getPermissions();

	/**
	 * Sets the permissions.
	 *
	 * @param permissions new permissions
	 */
	public void setPermissions(JsonArray permissions);

	/**
	 * Assigns the key used to verify one-time passwords.
	 *
	 * @param otpKey one-time password key to store
	 */
	public void setOtpKey(SecureObject otpKey);

	/**
	 * Returns the stored key used to verify one-time passwords.
	 *
	 * @return one-time password key
	 */
	public SecureObject getOtpKey();

	/**
	 * Returns the counter used for failed login attempts.
	 *
	 * @return counter maintained by the authentication flow
	 */
	public AtomicInteger getWrongLoginAttempts();

	/**
	 * Replaces the failed login attempt counter.
	 *
	 * @param wrongLoginAttempts counter to retain
	 */
	public void setWrongLoginAttempts(AtomicInteger wrongLoginAttempts);

	/** {@return the locale language tag} */
	public String getLang();

	/**
	 * Sets the locale language tag.
	 *
	 * @param lang locale language tag
	 */
	public void setLang(String lang);

	/** {@return the tenant identifier} */
	public String getTenantId();

	/**
	 * Sets the tenant identifier.
	 *
	 * @param tenantId tenant identifier
	 */
	public void setTenantId(String tenantId);

	/**
	 * Looks up an attribute in the profile object.
	 * @param attribute field name
	 * @return stored attribute, possibly null
	 */
	public default Object getAttribute(String attribute) {
		return getAttributes().getValue(attribute);
	}

	/**
	 * Obtains a profile field as text.
	 * @param attribute field name
	 * @return the field as text, possibly null
	 */
	public default String getAttributeAsString(String attribute) {
		return getAttributes().getString(attribute);
	}
}
