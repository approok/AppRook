package com.approok.core.threading;

import io.netty.channel.nio.NioEventLoopGroup;

import java.util.concurrent.TimeUnit;

/**
 * Submits the same task to a Netty event loop group on a one-second polling schedule.
 * The first tick is one second after construction. Each tick submits at most one invocation
 * when the occupied-slot count is below the configured limit. A task can overlap its previous
 * invocation and should release one slot in a {@code finally} block.
 *
 * <p>The slot counter and configuration fields are unsynchronized. Concurrent updates can
 * lose increments or decrements, so the count is unsuitable as a strict concurrency bound.
 * The caller owns the original group and shuts it down with
 * {@link io.netty.channel.EventLoopGroup#shutdownGracefully()} when polling is no longer needed.
 */
public class WorkerLoopGroup {

	private WiThreadFactory wiThreadFactory;
	private int poolSize;
	private NioEventLoopGroup eventLoopGroup;
	private int activeLoopSize;
	private WiRunnable<Object> runnable;


	/**
	 * Creates the group and begins polling once a second.
	 *
	 * @param threadFactory the thread factory for the group, or {@code null}
	 *                      to use the default factory
	 * @param pollSize the maximum number of active tasks
	 * @param runnable the task to schedule into available slots
	 */
	public WorkerLoopGroup(WiThreadFactory threadFactory, int pollSize, WiRunnable<Object> runnable) {
		setWiThreadFactory(threadFactory);
		setPoolSize(pollSize);
		setEventLoopGroup(new NioEventLoopGroup(pollSize + 1,
				threadFactory == null ? new AppRookThreadFactory() : threadFactory));
		this.setRunnable(runnable);
		startLoop();
	}

	private void startLoop() {

		eventLoopGroup.scheduleAtFixedRate(new AppRookRunnable<>() {
			@Override
			public void run() {

				if (getPoolSize() > getActiveLoopSize()) {
					WorkerLoopGroup.this.activeLoopSize++;
					eventLoopGroup.execute(getRunnable());
				}

			}
		}, 1000, 1000, TimeUnit.MILLISECONDS);

	}

	/**
	 * Decrements the occupied-slot count once. Pair each submitted invocation with one release,
	 * including on failure. Extra releases can make the count negative.
	 */
	public void releaseLoop() {

		this.activeLoopSize--;
	}

	/**
	 * Returns the configured factory reference.
	 *
	 * @return the configured factory, which may be {@code null}
	 */
	public WiThreadFactory getWiThreadFactory() {
		return wiThreadFactory;
	}

	/**
	 * Updates the configured factory reference. The running event loop group
	 * keeps the factory it received at construction.
	 *
	 * @param wiThreadFactory the configured factory reference
	 */
	public void setWiThreadFactory(WiThreadFactory wiThreadFactory) {
		this.wiThreadFactory = wiThreadFactory;
	}

	/**
	 * Returns the task limit.
	 *
	 * @return the maximum number of active tasks
	 */
	public int getPoolSize() {
		return poolSize;
	}

	/**
	 * Changes the threshold checked on each poll. A zero limit with no occupied slots disables
	 * new submissions. Changing the threshold leaves the underlying Netty thread count intact.
	 *
	 * @param poolSize active-slot threshold
	 */
	public void setPoolSize(int poolSize) {
		this.poolSize = poolSize;
	}

	/**
	 * Returns the backing event loop group.
	 *
	 * @return the current event loop group
	 */
	public NioEventLoopGroup getEventLoopGroup() {
		return eventLoopGroup;
	}

	/**
	 * Routes future task submissions to the supplied group. The original group still runs the
	 * polling callback. Keep a reference to it for shutdown if replacing the submission group.
	 *
	 * @param eventLoopGroup live group that can accept the task
	 */
	public void setEventLoopGroup(NioEventLoopGroup eventLoopGroup) {
		this.eventLoopGroup = eventLoopGroup;
	}

	/**
	 * Returns the number of occupied worker slots.
	 *
	 * @return the current slot count
	 */
	public int getActiveLoopSize() {
		return activeLoopSize;
	}

	/**
	 * Sets the number of occupied worker slots.
	 *
	 * @param activeLoopSize the count to record
	 */
	public void setActiveLoopSize(int activeLoopSize) {
		this.activeLoopSize = activeLoopSize;
	}

	/**
	 * Returns the task to submit on a polling tick.
	 *
	 * @return the currently configured task
	 */
	public WiRunnable<Object> getRunnable() {
		return runnable;
	}

	/**
	 * Sets the task to submit on future polling ticks.
	 *
	 * @param runnable the task to schedule
	 */
	public void setRunnable(WiRunnable<Object> runnable) {
		this.runnable = runnable;
	}

}
