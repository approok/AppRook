package com.approok.communication;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import com.google.api.services.gmail.GmailScopes;

/**
 * Settings for Gmail service-account authentication. Supply the account identity,
 * private key file, delegated mailbox and scopes permitted for the operation.
 * @author muharrem ugurelli
 */
public class GmailConfig {

	/** Creates a gmail configuration with its default settings. */
	public GmailConfig() {
	}
	private String applicationName;
	private String serviceAccountId;
	private Path serviceAccountPrivateKeyFromP12File;
	private List<String> scopes;
	private String serviceAccountUser;

	/**
	 * Gets the service account ID (typically an e-mail address) or {@code null} for
	 * none.
	 *
	 * @return the service account ID
	 */
	public String getServiceAccountId() {
		return serviceAccountId;
	}

	/**
	 * Sets the service account ID (typically an e-mail address)
	 *
	 * @param serviceAccountId new service account ID
	 */
	public void setServiceAccountId(String serviceAccountId) {
		this.serviceAccountId = serviceAccountId;
	}

	/**
	 * Gets the private key
	 *
	 * @return the service account private key from p12 file
	 */
	public Path getServiceAccountPrivateKeyFromP12File() {
		return serviceAccountPrivateKeyFromP12File;
	}

	/**
	 * Sets the private key to use with the service account flow
	 *
	 * @param serviceAccountPrivateKeyFromP12File new service account private key from p12 file
	 */
	public void setServiceAccountPrivateKeyFromP12File(Path serviceAccountPrivateKeyFromP12File) {
		this.serviceAccountPrivateKeyFromP12File = serviceAccountPrivateKeyFromP12File;
	}

	/** {@return the stored scope list, initialized on first read with the Gmail send scope} */
	public List<String> getScopes() {
		if (scopes == null) {
			scopes = Arrays.asList(GmailScopes.GMAIL_SEND);
		}
		return scopes;
	}

	/**
	 * Stores the supplied scopes by reference. Pass null to restore the default on the next read.
	 * @param scopes OAuth permission scopes requested by the service account
	 */
	public void setScopes(List<String> scopes) {
		this.scopes = scopes;
	}

	/**
	 * Gets the email address of the user the application is trying to impersonate
	 * in the service
	 *
	 * @return the service account user
	 */
	public String getServiceAccountUser() {
		return serviceAccountUser;
	}

	/**
	 * Sets the email address of the user the application is trying to impersonate
	 * in the service account flow
	 *
	 * @param serviceAccountUser new service account user
	 */
	public void setServiceAccountUser(String serviceAccountUser) {
		this.serviceAccountUser = serviceAccountUser;
	}

	/**
	 * Get the application name
	 *
	 * @return the application name
	 */
	public String getApplicationName() {
		return applicationName;
	}

	/**
	 * Sets the application name to be used in the UserAgent header of each request
	 *
	 * @param applicationName new application name
	 */
	public void setApplicationName(String applicationName) {
		this.applicationName = applicationName;
	}
}
