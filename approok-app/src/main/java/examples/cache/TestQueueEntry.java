package examples.cache;

import com.approok.core.worker.AbstractQueueEntry;

/** Simple queue entry with a string payload for the cache demonstrations. */
public class TestQueueEntry extends AbstractQueueEntry {

	private static final long serialVersionUID = -7876949989585522376L;

	/** Value. */
	public String val;

	/**
	 * Creates an example queue entry with the supplied text.
	 *
	 * @param val payload stored by this example entry
	 */
	public TestQueueEntry(String val) {
		super();
		this.val = val;
	
	}

}
