package com.approok.core.eventbus;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class ConsumerTrafficTest {
	@Test
	void ratesExpireWhileLifetimeTimingAndDeduplicatedErrorsRemain() {
		AtomicLong clock = new AtomicLong();
		var traffic = new ConsumerTraffic(clock::get);
		var first = traffic.begin();
		clock.set(MILLISECONDS.toNanos(3));
		first.finish();
		clock.set(MILLISECONDS.toNanos(5));
		first.observeReply(true, true);
		first.fail();
		first.observeReply(true, true);

		clock.set(SECONDS.toNanos(59));
		var second = traffic.begin();
		second.finish();
		assertEquals(2, traffic.snapshot().messagesInWindow());
		clock.set(SECONDS.toNanos(60));
		assertEquals(1, traffic.snapshot().messagesInWindow());
		clock.set(SECONDS.toNanos(120));
		var snapshot = traffic.snapshot();
		assertEquals(0, snapshot.messagesInWindow());
		assertEquals(2, snapshot.received());
		assertEquals(2, snapshot.processed());
		assertEquals(1, snapshot.errors());
		assertEquals(MILLISECONDS.toNanos(3), snapshot.processingNanos());
		assertEquals(MILLISECONDS.toNanos(3), snapshot.maxProcessingNanos());
		assertEquals(1, snapshot.replies());
		assertEquals(MILLISECONDS.toNanos(5), snapshot.replyNanos());
	}
}
