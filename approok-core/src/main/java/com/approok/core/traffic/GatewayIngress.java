package com.approok.core.traffic;

import static com.approok.core.traffic.TrafficDiagnostics.PRIVATE;
import static com.approok.core.traffic.TrafficDiagnostics.UNKNOWN;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.approok.core.traffic.TrafficDiagnostics.CountryData;
import com.approok.core.traffic.TrafficDiagnostics.CountryGroup;
import com.approok.core.traffic.TrafficDiagnostics.IngressReport;
import com.approok.core.traffic.TrafficDiagnostics.Window;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Series;

/** Counts request starts with a bounded, in-memory set of keyed address digests. */
public final class GatewayIngress {
	private final TrafficDiagnostics traffic;
	private final Function<InetAddress, String> countryLookup;
	private final CountryData countryData;
	private final GatewaySourceHistory history;
	private final ThreadLocal<Mac> mac = addressMac();
	private final Map<String, Group> groups = new HashMap<>();
	private final LinkedHashMap<AddressKey, Seen> addresses = new LinkedHashMap<>(16, 0.75f, true);
	private long lastEvictedAddress = Long.MIN_VALUE;
	private long lastMissingAddress = Long.MIN_VALUE;

	GatewayIngress(TrafficDiagnostics traffic, Function<InetAddress, String> countryLookup, CountryData countryData,
			GatewaySourceHistory history) {
		this.traffic = traffic;
		this.countryLookup = countryLookup;
		this.countryData = countryData;
		this.history = history;
	}

	/**
	 * {@return the calendar-based source history, or {@code null} when it is disabled}
	 */
	public GatewaySourceHistory sourceHistory() { return history; }
	CountryData countryData() { return countryData; }

	/**
	 * Records the accepted socket's numeric peer address.
	 *
	 * @param peer the source peer associated with this request
	 */
	public void record(InetAddress peer) {
		observePeer(peer).record();
	}

	/**
	 * Prepares the address observation for an accepted connection. The same handle can count each
	 * request.
	 *
	 * @param address the address to inspect
	 * @return the handle used to record requests for this peer
	 */
	public Peer observePeer(InetAddress address) {
		byte[] bytes = address == null ? null : address.getAddress();
		return new Peer(bytes == null ? null : addressKey(bytes), country(address, bytes),
				history == null ? null : new GatewaySourceHistory.Peer(address));
	}

	/**
	 * Represents one connection's source for gateway traffic accounting. Reuse the handle for
	 * requests on that connection.
	 */
	public final class Peer {
		private final AddressKey key;
		private final String country;
		private final GatewaySourceHistory.Peer calendarPeer;

		private Peer(AddressKey key, String country, GatewaySourceHistory.Peer calendarPeer) {
			this.key = key;
			this.country = country;
			this.calendarPeer = calendarPeer;
		}

		/** Counts one request from this connection. */
		public void record() {
			if (calendarPeer != null) history.recordPeer(calendarPeer);
			traffic.recordGatewayTrend(recordLive(key, country));
		}
	}

	private synchronized Series recordLive(AddressKey key, String country) {
		long now = traffic.currentTick();
		expire(now);
		Seen previous = key == null ? null : addresses.get(key);
		Group group = previous == null ? groups.computeIfAbsent(country, Group::new) : previous.group;
		group.requests.add(now, 1);
		if (key == null) {
			lastMissingAddress = now;
		} else if (previous != null) {
			previous.tick = now;
		} else {
			addresses.put(key, new Seen(group, now));
			group.uniqueIps++;
			if (addresses.size() > traffic.config().maxAddresses()) {
				Seen evicted = removeOldest();
				lastEvictedAddress = Math.max(lastEvictedAddress, evicted.tick);
			}
		}
		return group.series;
	}

	synchronized IngressReport sample() {
		long now = traffic.currentTick();
		expire(now);
		List<CountryGroup> observed = new ArrayList<>();
		for (var entry : groups.entrySet()) {
			Group group = entry.getValue();
			long requests = group.requests.total(now);
			if (requests > 0) {
				observed.add(new CountryGroup(entry.getKey(), group.uniqueIps, requests));
			}
		}
		return new IngressReport(observed, traffic.recent(lastEvictedAddress, now), countryData == CountryData.UNAVAILABLE,
				countryData, traffic.recent(lastMissingAddress, now));
	}

	private void expire(long now) {
		while (!addresses.isEmpty() && !traffic.recent(addresses.firstEntry().getValue().tick, now)) {
			removeOldest();
		}
	}

	private Seen removeOldest() {
		Seen removed = addresses.pollFirstEntry().getValue();
		removed.group.uniqueIps--;
		return removed;
	}

	private String country(InetAddress peer, byte[] address) {
		if (peer == null) return UNKNOWN;
		if (peer.isAnyLocalAddress() || peer.isLoopbackAddress() || peer.isLinkLocalAddress() || peer.isSiteLocalAddress()
				|| (address.length == 4 && (address[0] & 255) == 100 && (address[1] & 192) == 64)
				|| (address.length == 16 && (address[0] & 254) == 252)) return PRIVATE;
		String code = countryLookup.apply(peer);
		return code != null && code.length() == 2 && code.charAt(0) >= 'A' && code.charAt(0) <= 'Z'
				&& code.charAt(1) >= 'A' && code.charAt(1) <= 'Z' ? code : UNKNOWN;
	}

	private AddressKey addressKey(byte[] address) {
		var digest = ByteBuffer.wrap(mac.get().doFinal(address));
		return new AddressKey(digest.getLong(), digest.getLong());
	}

	private static ThreadLocal<Mac> addressMac() {
		byte[] key = new byte[32];
		new SecureRandom().nextBytes(key);
		var secret = new SecretKeySpec(key, "HmacSHA256");
		Arrays.fill(key, (byte) 0);
		return ThreadLocal.withInitial(() -> newMac(secret));
	}

	private static Mac newMac(SecretKeySpec secret) {
		try {
			Mac hmac = Mac.getInstance("HmacSHA256");
			hmac.init(secret);
			return hmac;
		} catch (GeneralSecurityException error) {
			throw new IllegalStateException("HmacSHA256 is unavailable", error);
		}
	}

	/**
	 * Identifies a source address while tracking the gateway's rolling window.
	 */
	private record AddressKey(long first, long second) {}

	/**
	 * Accumulates source and request counts for one reported group.
	 */
	private final class Group {
		private final Window requests = traffic.newWindow();
		private final Series series;
		private int uniqueIps;

		Group(String country) {
			series = new Series(Metric.GATEWAY_REQUESTS, null, null, country);
		}
	}

	/**
	 * Counts the active time buckets that still contain a previously seen source.
	 */
	private static final class Seen {
		private final Group group;
		private long tick;

		Seen(Group group, long tick) {
			this.group = group;
			this.tick = tick;
		}
	}
}
