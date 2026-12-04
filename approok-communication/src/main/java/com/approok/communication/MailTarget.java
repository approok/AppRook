package com.approok.communication;

import java.util.ArrayList;
import java.util.List;

/**
 * Mutable recipient lists for one message. Populate the To list before sending.
 * Getters and list setters expose or retain the original lists. Keep the lists stable
 * while a provider constructs the message.
 */
public class MailTarget {

	/** Creates a recipient list holder. Add destination addresses before sending. */
	public MailTarget() {
	}

	private List<String> to;
	private List<String> cc;
	private List<String> bcc;

	/** {@return a new target with all recipient lists initially unset} */
	public static MailTarget create() {
		return new MailTarget();
	}

	/**
	 * Appends an address, initializing the list on first use.
	 * @param to primary recipient address
	 * @return this target
	 */
	public MailTarget addTo(String to) {
		if (this.to == null) {
			this.to = new ArrayList<String>();
		}
		this.to.add(to);
		return this;
	}

	/**
	 * Appends an address, initializing the list on first use.
	 * @param cc copy recipient address
	 * @return this target
	 */
	public MailTarget addCc(String cc) {
		if (this.cc == null) {
			this.cc = new ArrayList<String>();
		}
		this.cc.add(cc);
		return this;
	}

	/**
	 * Appends an address, initializing the list on first use.
	 * @param bcc blind-copy recipient address
	 * @return this target
	 */
	public MailTarget addBcc(String bcc) {
		if (this.bcc == null) {
			this.bcc = new ArrayList<String>();
		}
		this.bcc.add(bcc);
		return this;
	}

	/** {@return the primary recipient list, or null if unset} */
	public List<String> getTo() {
		return to;
	}

	/**
	 * Stores the list by reference.
	 * @param to primary recipient list, or null to unset
	 * @return this target
	 */
	public MailTarget setTo(List<String> to) {
		this.to = to;
		return this;
	}

	/** {@return the copy recipient list, or null if unset} */
	public List<String> getCc() {
		return cc;
	}

	/**
	 * Stores the list by reference.
	 * @param cc copy recipient list, or null to unset
	 * @return this target
	 */
	public MailTarget setCc(List<String> cc) {
		this.cc = cc;
		return this;
	}

	/** {@return the blind-copy recipient list, or null if unset} */
	public List<String> getBcc() {
		return bcc;
	}

	/**
	 * Stores the list by reference.
	 * @param bcc blind-copy recipient list, or null to unset
	 * @return this target
	 */
	public MailTarget setBcc(List<String> bcc) {
		this.bcc = bcc;
		return this;
	}
}
