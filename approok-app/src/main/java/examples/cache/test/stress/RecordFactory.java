package examples.cache.test.stress;

// stress/model/RecordFactory.java

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

// WiLabs Json türlerini kullan

/** Builds synthetic invoice-shaped JSON records for cache workloads. */
public final class RecordFactory {

	/** Creates a record factory. */
	public RecordFactory() {
	}

	private static String randOf(String[] arr) {
		return arr[ThreadLocalRandom.current().nextInt(arr.length)];
	}

	private static String randomName() {
		return "Example Contact " + randOf(StressTestConfig.NAMES);
	}

	private static String randomCompany() {
		return "Example Company " + randOf(StressTestConfig.NAMES) + randOf(StressTestConfig.SURFIX);
	}

	private static JsonArray randomTags() {
		int n = ThreadLocalRandom.current().nextInt(1, 4);
		Set<String> set = new HashSet<>();
		while (set.size() < n)
			set.add(randOf(StressTestConfig.TAG_POOL));
		JsonArray arr = new JsonArray();
		for (String s : set)
			arr.add(s);
		return arr;
	}

	private static JsonArray randomPhones() {
		int n = ThreadLocalRandom.current().nextInt(1, 3);
		JsonArray arr = new JsonArray();
		for (int i = 0; i < n; i++) {
			String p = "202-555-01" + ThreadLocalRandom.current().nextInt(10, 100);
			arr.add(p);
		}
		return arr;
	}

	private static JsonArray randomContacts() {
		int n = ThreadLocalRandom.current().nextInt(1, 4);
		JsonArray arr = new JsonArray();
		for (int i = 0; i < n; i++) {
			arr.add(new JsonObject()
					.put("name", randomName())
					.put("email", "demo-" + UUID.randomUUID().toString().substring(0, 6) + "@example.com")
					.put("phones", randomPhones()));
		}
		return arr;
	}

	private static JsonArray randomTaxes() {
		int n = ThreadLocalRandom.current().nextInt(0, 2); // satırda 0-1 vergi
		JsonArray arr = new JsonArray();
		for (int i = 0; i < n; i++) {
			double base = ThreadLocalRandom.current().nextDouble(10, 2000);
			String type = randOf(StressTestConfig.TAX_TYPES);
			double rate = switch (type) {
			case "VAT" -> 0.20;
			case "SCT" -> 0.10;
			default -> 0.05;
			};
			arr.add(new JsonObject()
					.put("type", type)
					.put("base", base)
					.put("amount", base * rate));
		}
		return arr;
	}

	private static JsonArray randomLines() {
		int n = ThreadLocalRandom.current().nextInt(1, 8);
		JsonArray arr = new JsonArray();
		for (int i = 0; i < n; i++) {
			double qty = ThreadLocalRandom.current().nextDouble(1, 50);
			double price = ThreadLocalRandom.current().nextDouble(10, 5000);
			String code = switch (ThreadLocalRandom.current().nextInt(0, 5)) {
			case 0 -> "600-01-00" + ThreadLocalRandom.current().nextInt(1, 9);
			case 1 -> "601-02-00" + ThreadLocalRandom.current().nextInt(1, 9);
			case 2 -> "620-03-00" + ThreadLocalRandom.current().nextInt(1, 9);
			case 3 -> "630-04-00" + ThreadLocalRandom.current().nextInt(1, 9);
			default -> "649-05-00" + ThreadLocalRandom.current().nextInt(1, 9);
			};
			arr.add(new JsonObject()
					.put("itemCode", code)
					.put("qty", qty)
					.put("price", price)
					.put("amount", qty * price)
					.put("taxes", randomTaxes()));
		}
		return arr;
	}

	/**
	 * Creates one randomized invoice record for insertion in the workload.
	 *
	 * @param seq sequence supplied by the caller
	 * @return fresh mutable invoice object
	 */
	public static JsonObject newInvoice(long seq) {
		// key: INV:<YYYYMM>:<seq>
		int y = ThreadLocalRandom.current().nextInt(2021, 2026);
		int m = ThreadLocalRandom.current().nextInt(1, 13);
		long key = seq;

		JsonArray lines = randomLines();

		double total = 0.0;
		for (int i = 0; i < lines.size(); i++) {
			JsonObject ln = lines.getJsonObject(i);
			total += ln.getDouble("amount", 0.0);
			JsonArray taxes = ln.getJsonArray("taxes");
			for (int t = 0; t < taxes.size(); t++) {
				total += taxes.getJsonObject(t).getDouble("amount", 0.0);
			}
		}

		return new JsonObject()
				.put("key", key)
				.put("tenantId", "T-" + seq)
				.put("customer", new JsonObject()
						.put("name", randomCompany())
						.put("contact", new JsonObject()
								.put("rep", randomName())
								.put("phones", randomPhones())))
				.put("issueDate", "%04d-%02d-%02d"
						.formatted(y, m, ThreadLocalRandom.current().nextInt(1, 28)))
				.put("tags", randomTags())
				.put("total", total)
				.put("lines", lines)
				.put("contacts", randomContacts());
	}
}
