package com.approok.security;

import java.io.Serializable;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.AppRookUUID;

/**
 * Server-side challenge record containing the identifier, answer and rendered image.
 * Expose only the identifier and image to a client.
 */
public class Captcha implements Serializable {

	/** Creates a captcha with default field values. */
	public Captcha() {
	}

	private static final long serialVersionUID = 677913069735594443L;
	/** Identifier. */
	private String id;
	/** Value. */
	private String val;
	/** Image. */
	private byte[] image;
	/** Created time. */
	private long createdTime;

	/**
	 * Creates a challenge and renders its answer synchronously.
	 * @param val nonempty text to render
	 * @return challenge with a generated identifier and current creation time
	 */
	public static Captcha create(String val) {
		Captcha captcha = new Captcha();
		captcha.setId(AppRookUUID.timeBasedUUID().toString());
		captcha.val = val;
		captcha.createdTime = System.currentTimeMillis();
		captcha.setImage(CaptchaGenerator.generateImage(val));
		return captcha;
	}

	/**
	 * Generates and renders a random challenge.
	 * @param length positive answer length
	 * @return challenge record
	 */ 
	public static Captcha create(int length) {
		return Captcha.create(CaptchaGenerator.generateText(length));
	}

	/** {@return a JSON representation of the server-side challenge, including the answer} */
	public JsonObject toJsonObject() {
		return new JsonObject(Json.encode(this));
	}

	/** {@return the identifier} */
	public String getId() {
		return id;
	}

	/**
	 * Sets the identifier.
	 *
	 * @param id identifier
	 */
	public void setId(String id) {
		this.id = id;
	}

	/** {@return the value} */
	public String getVal() {
		return val;
	}

	/**
	 * Sets the value.
	 *
	 * @param val new value
	 */
	public void setVal(String val) {
		this.val = val;
	}

	/** {@return the challenge creation time in Unix epoch milliseconds} */
	public long getCreatedTime() {
		return createdTime;
	}

	/**
	 * Sets the created time.
	 *
	 * @param createdTime new created time
	 */
	public void setCreatedTime(long createdTime) {
		this.createdTime = createdTime;
	}

	/** {@return the stored PNG byte array by reference} */
	public byte[] getImage() {
		return image;
	}

	/**
	 * Stores the image bytes by reference.
	 * @param image PNG bytes
	 */
	public void setImage(byte[] image) {
		this.image = image;
	}

}
