package com.approok.core.collection;

import com.approok.core.async.Handler;
import com.approok.core.type.QueueCapacityMode;

import java.util.AbstractQueue;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * A mutable FIFO queue with an overflow policy. {@code ACCEPT_NEW} evicts the oldest element,
 * {@code CLEAR_ALL} drops previous contents and {@code HOLD_EXISTING} refuses the new element.
 * Use {@link #peek()} to inspect the next value or {@link #poll()} to remove it. Both return
 * {@code null} when empty. The queue is unsynchronized.
 *
 * {@snippet :
 * import com.approok.core.collection.QueueList;
 * import com.approok.core.type.QueueCapacityMode;
 *
 * QueueList<String> queue = new QueueList<>(2, QueueCapacityMode.ACCEPT_NEW);
 * queue.add("first");
 * queue.add("second");
 * queue.add("third");
 * String next = queue.poll(); // "second"
 * }
 *
 * @param <E> non-null element type
 */
public class QueueList<E> extends AbstractQueue<E> {

	private long capacity;
	private QueueCapacityMode capacityMode;
	// elements to be stored on this queue
	private final ArrayDeque<E> elements;
	private Handler<Throwable> onQueueFullException;

	/**
	 * Creates an empty queue.
	 * @param capacity element count at which overflow handling begins
	 * @param capacityMode non-null policy when the capacity is reached
	 */
	public QueueList(int capacity, QueueCapacityMode capacityMode) {
		this.elements = new ArrayDeque<E>();
		this.capacity = capacity;
		this.capacityMode = capacityMode;
	}

	/**
	 * Applies the overflow policy if full, appending accepted values at the tail.
	 * @param e non-null element
	 * @return true if the element was appended
	 */
	@Override
	public boolean offer(E e) {
		if (size() >= capacity) {
			switch (capacityMode) {
			case ACCEPT_NEW: {
				if (!elements.isEmpty()) {
					elements.removeFirst();
				}
				elements.addLast(e);
				return true;
			}
			case CLEAR_ALL:
				clear();
				elements.addLast(e);
				return true;
			case HOLD_EXISTING:
				return false;
			default:
				return false;
			}
		} else {
			elements.addLast(e);
			return true;
		}

	}

	/**
	 * Offers the element and invokes the installed full-queue handler on rejection.
	 * @param e non-null element
	 * @return true if the element was appended
	 */
	@Override
	public boolean add(E e) {
		if (offer(e))
			return true;
		else {
			if (onQueueFullException!= null) {
				onQueueFullException.handle(new Throwable("Queue is full Queue capacity -> "+capacity));
			}
			return false;
		}
	}
	
	/** {@return the newest element, or null if empty} */
	public E last() {
		return isEmpty() ? null :elements.getLast();
	}
	
	/** {@return the oldest element, or null if empty} */
	public E first() {
		return isEmpty() ? null :elements.getFirst();
	}


	/** {@return the removed oldest element, or null if empty} */
	@Override
	public E poll() {
		return elements.pollFirst();
	}

	/** {@return the oldest element, or null if empty} */
	@Override
	public E peek() {
		return elements.peekFirst();
	}

	/**
	 * Returns the live deque iterator in oldest-to-newest order.
	 *
	 * @return iterator over current elements
	 */
	@Override
	public Iterator<E> iterator() {
		return elements.iterator();
	}

	/** {@inheritDoc} */
	@Override
	public int size() {
		return elements.size();
	}

	/** {@return the configured overflow threshold in elements} */
	public long capacity() {
		return capacity;
	}
	
	/** {@inheritDoc} */
	@Override
	public void clear() {
		elements.clear();
	}

	/**
	 * Changes the threshold for future insertions. Existing elements stay in the queue.
	 * @param capacity overflow threshold in elements
	 */
	public void setCapacity(long capacity) {
		this.capacity = capacity;
	}

	/** {@return the configured overflow policy} */
	public QueueCapacityMode getCapacityMode() {
		return capacityMode;
	}

	/**
	 * Selects an overflow policy for future offers.
	 * @param capacityMode non-null overflow policy
	 */
	public void setCapacityMode(QueueCapacityMode capacityMode) {
		this.capacityMode = capacityMode;
	}

	/** {@return the mutable backing deque, whose direct modifications bypass capacity checks} */
	public ArrayDeque<E> elements() {
		return elements;
	}

	/** {@return the installed rejection callback, or null if absent} */
	public Handler<Throwable> onQueueFullException() {
		return onQueueFullException;
	}

	/**
	 * Registers an inline callback for rejections through {@link #add(Object)}.
	 * @param onQueueFullException callback, or null to clear it
	 */
	public void onQueueFullException(Handler<Throwable> onQueueFullException) {
		this.onQueueFullException = onQueueFullException;
	}

}
