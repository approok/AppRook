package examples;

import io.netty.channel.nio.NioEventLoopGroup;

/** Manual experiment with concurrent runnable execution. */
public class TestBlank {

	/** Creates a test blank with default field values. */
	public TestBlank() {
	}

	/**
	 * Runs the test blank example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {
		NioEventLoopGroup eventLoopGroup = new NioEventLoopGroup(100);
		System.out.println(eventLoopGroup.executorCount());
		for (int i = 0; i < 100; i++) {
			eventLoopGroup.execute(new Runnable() {

				@Override
				public void run() {
					// System.out.println(Thread.currentThread().getId());
				}
			});

		}

		for (int i = 0; i < 100; i++) {
			eventLoopGroup.execute(new Runnable() {

				@Override
				public void run() {
					// System.out.println("xxxxxx - " + Thread.currentThread().getId());
				}
			});

		}

	}
}
