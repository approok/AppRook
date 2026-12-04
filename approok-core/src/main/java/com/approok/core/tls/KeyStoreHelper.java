package com.approok.core.tls;

import com.approok.core.Arguments;
import com.approok.core.buffer.Buffer;
import io.netty.util.internal.PlatformDependent;

import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509KeyManager;
import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.stream.Collectors;

/** Loads and processes key stores for TLS configuration. */
public class KeyStoreHelper {

	/** Keys. */
	protected final Map<String, Key> mKeys = new HashMap<>();
	/** Certs. */
	protected final Map<String, Certificate> mCerts = new HashMap<>();
	private final Map<String, X509KeyManager> wildcardMgrMap = new HashMap<>();
	private final Map<String, X509KeyManager> mgrMap = new HashMap<>();
	/** Password. */
	protected char[] mPassword;
	/** Key store. */
	protected KeyStore mKeyStore;
	/** Type. */
	protected String type;

	/**
	 * Create a helper instance with the given parameters
	 *
	 * @param buffer the buffer containing the key store
	 * @param type type for this operation
	 * @param password password for this operation
	 */
	public KeyStoreHelper(Buffer buffer, String type, char[] password) {

		try {
			this.type = type;
			this.mPassword = password;
			this.mKeyStore = KeyStore.getInstance(type);

			mKeyStore.load(new ByteArrayInputStream(buffer.getBytes()), mPassword);

			for (String alias : Collections.list(mKeyStore.aliases())) {
				Key pkey = mKeyStore.getKey(alias, mPassword);
				if (pkey != null) {
					mKeys.put(alias.toLowerCase(), pkey);
				}
				Certificate cert = mKeyStore.getCertificate(alias);
				if (cert != null) {
					mCerts.put(alias.toLowerCase(), cert);
				}

				if (mKeyStore.isKeyEntry(alias) && cert instanceof X509Certificate) {
					X509Certificate x509Cert = (X509Certificate) cert;
					Collection<List<?>> ans = x509Cert.getSubjectAlternativeNames();
					List<String> domains = new ArrayList<>();
					if (ans != null) {
						for (List<?> l : ans) {
							if (l.size() == 2 && l.get(0) instanceof Number && ((Number) l.get(0)).intValue() == 2) {
								String dns = l.get(1).toString();
								domains.add(dns);
							}
						}
					}
					String dn = x509Cert.getSubjectX500Principal().getName();
					domains.addAll(getX509CertificateCommonNames(dn));
					if (!domains.isEmpty()) {
						PrivateKey key = (PrivateKey) mKeyStore.getKey(alias, mPassword);
						Certificate[] tmp = mKeyStore.getCertificateChain(alias);
						if (tmp == null) {
							continue;
						}
						List<X509Certificate> chain = Arrays.asList(tmp).stream().map(c -> (X509Certificate) c)
								.collect(Collectors.toList());
						X509KeyManager mgr = new X509KeyManager() {
							@Override
							public String[] getClientAliases(String s, Principal[] principals) {
								throw new UnsupportedOperationException();
							}

							@Override
							public String chooseClientAlias(String[] strings, Principal[] principals, Socket socket) {
								throw new UnsupportedOperationException();
							}

							@Override
							public String[] getServerAliases(String s, Principal[] principals) {
								throw new UnsupportedOperationException();
							}

							@Override
							public String chooseServerAlias(String s, Principal[] principals, Socket socket) {
								throw new UnsupportedOperationException();
							}

							@Override
							public X509Certificate[] getCertificateChain(String s) {
								return chain.toArray(new X509Certificate[0]);
							}

							@Override
							public PrivateKey getPrivateKey(String s) {
								return key;
							}
						};
						for (String domain : domains) {
							if (domain.startsWith("*.")) {
								wildcardMgrMap.put(domain.substring(2), mgr);
							} else {
								mgrMap.put(domain, mgr);
							}
						}
					}
				}
			}

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Creates a key store helper with the supplied configuration.
	 *
	 * @param config settings to use
	 * @throws Exception the operation reports an error
	 */
	public KeyStoreHelper(KeyStoreConfig config) throws Exception {
		this(config.getBuffer(), config.getType(), config.getPassword());
	}

	/**
	 * Returns the x509 certificate common names.
	 *
	 * @param dn dn for this operation
	 * @return the x509 certificate common names
	 * @throws Exception the requested x509 certificate common names cannot be obtained
	 */
	public static List<String> getX509CertificateCommonNames(String dn) throws Exception {
		List<String> names = new ArrayList<>();
		if (!PlatformDependent.isAndroid()) {
			LdapName ldapDN = new LdapName(dn);
			for (Rdn rdn : ldapDN.getRdns()) {
				if (rdn.getType().equalsIgnoreCase("cn")) {
					String name = rdn.getValue().toString();
					names.add(name);
				}
			}
		} else {
			String[] rdns = dn.trim().split("[,;]");
			for (String rdn : rdns) {
				String[] nvp = rdn.trim().split("=");
				if (nvp.length == 2 && "cn".equalsIgnoreCase(nvp[0])) {
					names.add(nvp[1]);
				}
			}
		}

		return names;
	}

	/**
	 * Returns the private key.
	 *
	 * @param alias alias for this operation
	 * @return the private key
	 */
	public PrivateKey getPrivateKey(String alias) {

		Key key = mKeys.get(alias.toLowerCase());

		if (key instanceof PrivateKey pk) {
			return pk;
		} else {
			Arguments.check(key instanceof PrivateKey, " is not a Private Key");
			return null;
		}

	}

	/**
	 * Returns the public key.
	 *
	 * @param alias alias for this operation
	 * @return the public key
	 */
	public PublicKey getPublicKey(String alias) {

		Certificate key = mCerts.get(alias.toLowerCase());

		if (key.getPublicKey() != null) {
			return key.getPublicKey();
		} else {
			Arguments.check(key instanceof Certificate, " The Certificate not contains public key ");
			return null;
		}

	}

	/**
	 * Returns the certificate.
	 *
	 * @param alias alias for this operation
	 * @return the certificate
	 */
	public X509Certificate getCertificate(String alias) {
		Certificate key = mCerts.get(alias.toLowerCase());
		if (key instanceof X509Certificate pk) {
			return pk;
		} else {
			Arguments.check(key instanceof Certificate, " is not a X509Certificate ");
			return null;
		}

	}

	/**
	 * Returns the key manager factory.
	 *
	 * @return the key manager factory
	 * @throws Exception the requested key manager factory cannot be obtained
	 */
	public KeyManagerFactory getKeyManagerFactory() throws Exception {
		KeyManagerFactory fact = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		fact.init(mKeyStore, mPassword);
		return fact;
	}

	/**
	 * Returns the trust manager factory.
	 *
	 * @return the trust manager factory
	 * @throws Exception the requested trust manager factory cannot be obtained
	 */
	public TrustManagerFactory getTrustManagerFactory() throws Exception {
		TrustManagerFactory fact = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		fact.init(mKeyStore);
		return fact;
	}

	/**
	 * Returns the key mgr.
	 *
	 * @param serverName server name for this operation
	 * @return the key mgr
	 */
	public X509KeyManager getKeyMgr(String serverName) {
		X509KeyManager mgr = mgrMap.get(serverName);
		if (mgr == null && !wildcardMgrMap.isEmpty()) {
			int index = serverName.indexOf('.') + 1;
			if (index > 0) {
				String s = serverName.substring(index);
				mgr = wildcardMgrMap.get(s);
			}
		}
		return mgr;
	}

}
