package com.approok.core.traffic;

/** Fixed-size HyperLogLog with register-wise union and small-cardinality linear counting. */
public final class DenseHyperLogLog {
	private DenseHyperLogLog() {}

	static void add(byte[] registers, int precision, long hash) {
		int index = (int) (hash >>> (64 - precision));
		int rank = Math.min(Long.numberOfLeadingZeros(hash << precision) + 1, 65 - precision);
		if (rank > registers[index]) registers[index] = (byte) rank;
	}

	/**
	 * Checks that the sketch has the expected number of registers and valid register values.
	 *
	 * @param registers the encoded registers to check
	 * @param precision the precision used to create the sketch
	 * @return whether the sketch matches the requested precision
	 */
	public static boolean valid(byte[] registers, int precision) {
		if (precision < 8 || precision > 16 || registers == null || registers.length != (1 << precision)) return false;
		for (byte rank : registers) {
			if (rank < 0 || rank > 65 - precision) return false;
		}
		return true;
	}

	/**
	 * Merges compatible sketches in place by taking the larger value at each register.
	 *
	 * @param target the sketch to update
	 * @param source the sketch to merge, with the same precision as the target
	 */
	public static void merge(byte[] target, byte[] source) {
		if (target.length != source.length) throw new IllegalArgumentException("Incompatible HLL register counts");
		for (int i = 0; i < target.length; i++) target[i] = (byte) Math.max(target[i], source[i]);
	}

	/**
	 * Estimates how many distinct values have been added to a dense sketch.
	 *
	 * @param registers the sketch's registers
	 * @return the estimated distinct count
	 */
	public static long estimate(byte[] registers) {
		double inverseSum = 0;
		int empty = 0;
		for (byte rank : registers) {
			inverseSum += Math.scalb(1.0, -rank);
			if (rank == 0) empty++;
		}
		int count = registers.length;
		double estimate = (0.7213 / (1 + 1.079 / count)) * count * count / inverseSum;
		if (empty > 0 && estimate <= 2.5 * count) estimate = count * Math.log((double) count / empty);
		return Math.round(estimate);
	}
}
