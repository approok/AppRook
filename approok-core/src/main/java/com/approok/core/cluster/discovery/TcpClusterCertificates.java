package com.approok.core.cluster.discovery;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.UUID;

import javax.net.ssl.SSLPeerUnverifiedException;

import com.approok.core.tls.KeyStoreConfig;

/** Selects and checks the member identity carried by TCP cluster certificates. */
final class TcpClusterCertificates {
	private static final String MEMBER_URI = "urn:approok:cluster:";

	private TcpClusterCertificates() {}

	static String member(KeyStoreConfig config, String clusterId) throws GeneralSecurityException, IOException {
		char[] password = config.getPassword();
		try {
			var store = KeyStore.getInstance(config.getType());
			try (var input = new ByteArrayInputStream(config.getBuffer().getBytes())) {
				store.load(input, password);
			}
			String member = null;
			var aliases = store.aliases();
			while (aliases.hasMoreElements()) {
				String alias = aliases.nextElement();
				if (!store.isKeyEntry(alias) || !(store.getKey(alias, password) instanceof PrivateKey)) continue;
				var chain = store.getCertificateChain(alias);
				String candidate = member(chain, clusterId);
				if (member != null && !member.equals(candidate)) {
					throw new SSLPeerUnverifiedException("TCP cluster key store has multiple member identities");
				}
				((X509Certificate) chain[0]).checkValidity();
				member = candidate;
			}
			if (member == null) throw new SSLPeerUnverifiedException("TCP cluster key store has no private key and certificate");
			return member;
		} finally {
			Arrays.fill(password, '\0');
		}
	}

	static String member(Certificate[] chain, String clusterId) throws SSLPeerUnverifiedException {
		if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate leaf)) {
			throw new SSLPeerUnverifiedException("TCP cluster requires a certificate on both ends");
		}
		String clusterPrefix = MEMBER_URI + clusterId + ":member:";
		String identity = null;
		try {
			var alternativeNames = leaf.getSubjectAlternativeNames();
			if (alternativeNames != null) {
				for (var name : alternativeNames) {
					if (name.size() < 2 || !Integer.valueOf(6).equals(name.get(0))
							|| !(name.get(1) instanceof String uri) || !uri.startsWith(MEMBER_URI)) continue;
					if (identity != null || !uri.startsWith(clusterPrefix)) {
						throw new SSLPeerUnverifiedException("TCP cluster certificate has an ambiguous or different cluster identity");
					}
					String member = uri.substring(clusterPrefix.length());
					if (!UUID.fromString(member).toString().equals(member)) {
						throw new SSLPeerUnverifiedException("TCP cluster certificate member identity must be a canonical UUID");
					}
					identity = uri;
				}
			}
		} catch (CertificateParsingException | IllegalArgumentException invalid) {
			var rejected = new SSLPeerUnverifiedException("Invalid TCP cluster certificate member identity");
			rejected.initCause(invalid);
			throw rejected;
		}
		if (identity == null) throw new SSLPeerUnverifiedException("TCP cluster certificate requires a member URI SAN");
		return identity;
	}
}
