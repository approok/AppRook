package com.approok.cache.query.eval;


import java.util.*;

/**
 * Retains up to a fixed number of the smallest elements in comparator order. A later
 * item that compares equal to the current worst item leaves the earlier item in the heap.
 * Use a fresh sorter for each ordered evaluation.
 * @param <T> sortable element type
 */
final class BoundedSorter<T> {

    private final PriorityQueue<T> heap;
    private final int capacity;
    private final Comparator<T> cmp;

    /**
     * Creates a sorter with the specified sort order.
     * @param capacity positive number of retained elements
     * @param ascComparator ordering to use for the final list
     */
    BoundedSorter(int capacity, Comparator<T> ascComparator) {
        this.capacity = capacity;
        this.cmp = ascComparator;
        // reverse comparator -> max-heap, so heap.peek() is the worst element
        this.heap = new PriorityQueue<>(capacity, ascComparator.reversed());
    }

    /**
     * Adds the element if space remains or if it outranks the worst retained element.
     * @param item element to consider
     */
    void offer(T item) {
        if (capacity <= 0) return;
        if (heap.size() < capacity) {
            heap.offer(item);
            return;
        }
        T worst = heap.peek();
        if (cmp.compare(item, worst) < 0) {
            heap.poll();
            heap.offer(item);
        }
    }

    /** {@return a new list of retained elements in comparator order} */
    List<T> toSortedList() {
        ArrayList<T> out = new ArrayList<>(heap);
        out.sort(cmp); // ascending
        return out;
    }
}
