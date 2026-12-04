package com.wilabs.worker;

import com.approok.core.worker.AbstractQueueEntry;

public class TestQueueEntry extends AbstractQueueEntry {

	private static final long serialVersionUID = -7876949989585522376L;

	public String val;

	public TestQueueEntry(String val) {
		this.val = val;
	}

}
