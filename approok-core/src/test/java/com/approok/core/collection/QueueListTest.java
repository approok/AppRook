package com.approok.core.collection;

import com.approok.core.type.QueueCapacityMode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QueueListTest {
    @Test
    void peekAndPollUseTheSameFifoHeadAndReturnNullWhenEmpty() {
        QueueList<Integer> queue = new QueueList<>(2, QueueCapacityMode.HOLD_EXISTING);
        queue.add(1);
        queue.add(2);

        assertEquals(1, queue.peek());
        assertEquals(1, queue.poll());
        assertEquals(2, queue.poll());
        assertNull(queue.peek());
        assertNull(queue.poll());
    }

    @Test
    void holdExistingRejectsTheNewElementAndKeepsTheQueueInOrder() {
        QueueList<Integer> queue = new QueueList<>(2, QueueCapacityMode.HOLD_EXISTING);
        queue.add(1);
        queue.add(2);

        assertFalse(queue.add(3));
        assertEquals(List.of(1, 2), List.copyOf(queue));
    }

    @Test
    void acceptNewEvictsOnlyTheOldestElement() {
        QueueList<Integer> queue = new QueueList<>(2, QueueCapacityMode.ACCEPT_NEW);
        queue.add(1);
        queue.add(2);

        assertTrue(queue.add(3));
        assertEquals(List.of(2, 3), List.copyOf(queue));
        assertEquals(2, queue.first());
        assertEquals(3, queue.last());
    }

    @Test
    void clearAllDropsEveryExistingElementOnOverflow() {
        QueueList<Integer> queue = new QueueList<>(2, QueueCapacityMode.CLEAR_ALL);
        queue.add(1);
        queue.add(2);

        assertTrue(queue.add(3));
        assertEquals(List.of(3), List.copyOf(queue));
    }
}
