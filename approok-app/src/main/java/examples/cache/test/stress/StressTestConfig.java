// stress/StressTestConfig.java
package examples.cache.test.stress;

/** Names workload parameters and synthetic value pools for the manual cache stress example. */
public final class StressTestConfig {

    /** Creates a stress test configuration with its default settings. */
    public StressTestConfig() {
    }
    /** Cache name. */
    public static final String CACHE_NAME = "demo:invoices:v1";
    /** Total records. */
    public static final int TOTAL_RECORDS = 1_000_000;
    /** Batch size. */
    public static final int BATCH_SIZE = 10_000;         // loader batch
    /** Loader threads. */
    public static final int LOADER_THREADS = 8;          // paralel yükleme
    /** Query threads. */
    public static final int QUERY_THREADS  = 16;         // sorgu eşzamanlılığı
    /** Warmup queries. */
    public static final int WARMUP_QUERIES = 200;        // JIT ısınması
    /** Measure queries. */
    public static final int MEASURE_QUERIES = 2000;

    // Veri dağılımları
    /** Tag pool. */
    public static final String[] TAG_POOL = {"urgent","vip","overdue","consignment","export","local","trial"};
    /** Tax types. */
    public static final String[] TAX_TYPES = {"VAT","SCT","WITHHOLDING"};
    /** Names. */
    public static final String[] NAMES     = {"01", "02", "03", "04", "05", "06", "07", "08"};
    /** Surfix. */
    public static final String[] SURFIX    = {"A", "B", "C", "D", "E", "F"};
}
