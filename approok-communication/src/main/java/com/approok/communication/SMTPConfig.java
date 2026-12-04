package com.approok.communication;

/**
 * Basic SMTP configuration class
 *
 * @author muharem ugurelli
 *
 */
// TODO Create interface for configs
/**
 * SMTP relay and credential settings. Use {@link #create(String, int)} to choose the
 * endpoint. TLS starts on connect by default. Choose STARTTLS when required by the relay.
 */
public class SMTPConfig {

	/** Creates a SMTP configuration with its default settings. */
	public SMTPConfig() {
	}

	/** Default message-body character set used by convenience send methods. */
	public static final String DEFAULT_CHARSET = "UTF-8";

	private String host;
	private int port;
	private String userName;
	private String password;
	private boolean SSLOnConnect = true;
	private boolean startTLS = false;

	/**
	 * Creates settings for a relay with the default TLS flags.
	 * @param host SMTP server hostname
	 * @param port SMTP server TCP port
	 * @return mutable settings
	 */
	public static SMTPConfig create(String host, int port) {
		SMTPConfig smtpConfig = new SMTPConfig();
		smtpConfig.setHost(host);
		smtpConfig.setPort(port);
		return smtpConfig;
	}

	/**  {@return SMTP server hostname} */
	public String getHost() {
		return host;
	}

	/**
	 * Sets SMTP server hostname.
	 * @param host configured value
	 * @return this configuration
	 */
	public SMTPConfig setHost(String host) {
		this.host = host;
		return this;
	}

	/**  {@return SMTP server TCP port} */
	public int getPort() {
		return port;
	}

	/**
	 * Sets SMTP server TCP port.
	 * @param port configured value
	 * @return this configuration
	 */
	public SMTPConfig setPort(int port) {
		this.port = port;
		return this;
	}

	/**  {@return authentication username} */
	public String getUserName() {
		return userName;
	}

	/**
	 * Sets authentication username.
	 * @param userName configured value
	 * @return this configuration
	 */
	public SMTPConfig setUserName(String userName) {
		this.userName = userName;
		return this;
	}

	/**  {@return authentication credential} */
	public String getPassword() {
		return password;
	}

	/**
	 * Sets authentication credential.
	 * @param password configured value
	 * @return this configuration
	 */
	public SMTPConfig setPassword(String password) {
		this.password = password;
		return this;
	}

	/**  {@return whether TLS starts at connection establishment} */
	public boolean isSSLOnConnect() {
		return SSLOnConnect;
	}

	/**
	 * Sets whether TLS starts at connection establishment.
	 * @param sSLOnConnect configured flag
	 * @return this configuration
	 */
	public SMTPConfig setSSLOnConnect(boolean sSLOnConnect) {
		SSLOnConnect = sSLOnConnect;
		return this;
	}

	/**  {@return whether the client requires the SMTP connection to upgrade to TLS} */
	public boolean isStartTLS() {
		return startTLS;
	}

	/**
	 * Sets whether the client requires the SMTP connection to upgrade to TLS.
	 * @param startTLS configured flag
	 * @return this configuration
	 */
	public SMTPConfig setStartTLS(boolean startTLS) {
		this.startTLS = startTLS;
		return this;
	}
}
