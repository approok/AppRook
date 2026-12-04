package com.approok.web.http;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import io.netty.util.NetUtil;

/** Local lookup for UTF-8 country CSV files with inclusive IP start, IP end and country fields. */
final class IpCountryRanges implements Function<InetAddress, String> {
	private static final long MAX_FILE_BYTES = 128L * 1024 * 1024;
	private static final int MAX_RANGES = 2_000_000;
	private static final Set<String> ISO_COUNTRIES = Set.of(Locale.getISOCountries());
	private final NavigableMap<BigInteger, Range> ipv4 = new TreeMap<>();
	private final NavigableMap<BigInteger, Range> ipv6 = new TreeMap<>();

	static IpCountryRanges load(Path file) throws IOException {
		if (!Files.isRegularFile(file) || Files.size(file) > MAX_FILE_BYTES) throw new IOException("Invalid country file");
		var ranges = new IpCountryRanges();
		try (var reader = Files.newBufferedReader(file)) {
			String line;
			int lineNumber = 0;
			int entries = 0;
			while ((line = reader.readLine()) != null) {
				lineNumber++;
				if (lineNumber == 1 && line.startsWith("\ufeff")) line = line.substring(1);
				if (line.isBlank() || (entries == 0 && line.equals("ip_start,ip_end,country"))) continue;
				if (++entries > MAX_RANGES || line.length() > 256) throw invalidRow(lineNumber);
				ranges.add(line, lineNumber);
			}
			if (entries == 0) throw new IOException("Empty country file");
		}
		return ranges;
	}

	private void add(String line, int number) throws IOException {
		String[] fields = line.split(",", -1);
		if (fields.length != 3) throw invalidRow(number);
		byte[] first = NetUtil.createByteArrayFromIpAddressString(unquote(fields[0]));
		byte[] last = NetUtil.createByteArrayFromIpAddressString(unquote(fields[1]));
		String country = unquote(fields[2]);
		if (first == null || last == null || first.length != last.length || !country.matches("[A-Z]{2}")) {
			throw invalidRow(number);
		}
		var start = new BigInteger(1, first);
		var end = new BigInteger(1, last);
		var table = first.length == 4 ? ipv4 : ipv6;
		var previous = table.floorEntry(start);
		var next = table.ceilingEntry(start);
		if (start.compareTo(end) > 0 || (previous != null && previous.getValue().end().compareTo(start) >= 0)
				|| (next != null && next.getKey().compareTo(end) <= 0)) throw invalidRow(number);
		table.put(start, new Range(end, ISO_COUNTRIES.contains(country) ? country : null));
	}

	@Override
	public String apply(InetAddress peer) {
		byte[] bytes = peer.getAddress();
		var numeric = new BigInteger(1, bytes);
		var candidate = (bytes.length == 4 ? ipv4 : ipv6).floorEntry(numeric);
		return candidate != null && candidate.getValue().end().compareTo(numeric) >= 0
				? candidate.getValue().country() : null;
	}

	private static String unquote(String field) {
		String value = field.strip();
		return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
				? value.substring(1, value.length() - 1) : value;
	}

	private static IOException invalidRow(int line) {
		return new IOException("Invalid or overlapping country range at line " + line);
	}

	/**
	 * Associates an address interval with a country code.
	 */
	private record Range(BigInteger end, String country) {}
}
