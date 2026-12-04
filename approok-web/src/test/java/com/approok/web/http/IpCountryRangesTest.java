package com.approok.web.http;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import com.approok.core.traffic.TrafficDiagnostics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IpCountryRangesTest {
	@TempDir Path directory;

	@Test
	void classifiesNumericIpv4AndIpv6AndKeepsPrivateAddressesSeparate() throws Exception {
		var file = Files.writeString(directory.resolve("country.csv"), """
				ip_start,ip_end,country
				8.8.8.0,8.8.8.255,US
				78.160.0.0,78.191.255.255,TR
				"2001:4860::","2001:4860:ffff:ffff:ffff:ffff:ffff:ffff","US"
				fc00::,fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff,TR
				""");
		var ranges = IpCountryRanges.load(file);
		assertEquals("US", ranges.apply(InetAddress.getByName("8.8.8.255")));
		assertEquals("TR", ranges.apply(InetAddress.getByName("78.160.1.2")));
		assertEquals("US", ranges.apply(InetAddress.getByName("2001:4860::8888")));
		assertNull(ranges.apply(InetAddress.getByName("8.8.9.0")));
		var traffic = new TrafficDiagnostics();
		var ingress = traffic.enableGateway(ranges, false);
		ingress.record(InetAddress.getByName("78.160.1.2"));
		ingress.record(InetAddress.getByName("2001:4860::8888"));
		ingress.record(InetAddress.getByName("fd00::3"));
		ingress.record(InetAddress.getByName("127.0.0.1"));
		ingress.record(InetAddress.getByName("1.1.1.1"));
		var groups = traffic.sample("gateway").gatewayIngress().groups();
		assertTrue(groups.contains(new TrafficDiagnostics.CountryGroup("TR", 1, 1)));
		assertTrue(groups.contains(new TrafficDiagnostics.CountryGroup("US", 1, 1)));
		assertTrue(groups.contains(new TrafficDiagnostics.CountryGroup("PRIVATE", 2, 2)));
		assertTrue(groups.contains(new TrafficDiagnostics.CountryGroup("UNKNOWN", 1, 1)));
	}

	@Test
	void rejectsOverlappingRangesAndHostnameFields() throws Exception {
		var overlapping = Files.writeString(directory.resolve("overlap.csv"),
				"8.8.8.0,8.8.8.255,US\n8.8.8.255,8.8.9.1,TR\n");
		assertThrows(IOException.class, () -> IpCountryRanges.load(overlapping));
		var hostname = Files.writeString(directory.resolve("hostname.csv"), "localhost,8.8.8.255,US\n");
		assertThrows(IOException.class, () -> IpCountryRanges.load(hostname));
	}
}
