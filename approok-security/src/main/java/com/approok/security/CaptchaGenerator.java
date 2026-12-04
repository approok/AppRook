package com.approok.security;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Random;

import javax.imageio.ImageIO;

import org.apache.commons.lang3.RandomStringUtils;

/**
 * Creates challenge text and renders it into a PNG on the calling thread. Use the
 * provider API when the generated challenge must be retained for validation.
 * @author Muharrem Ugurelli
 */
public class CaptchaGenerator {

	/** Creates a captcha generator with default field values. */
	public CaptchaGenerator() {
	}

	/**
	 * Generates alphanumeric challenge text with the requested size.
	 * @param length number of characters
	 * @return generated text
	 */
	public static String generateText(int length) {
		return RandomStringUtils.random(length, true, true);
	}

	/**
	 * Renders the supplied challenge into a 225-by-50 pixel PNG.
	 * @param text nonempty text to display
	 * @return PNG bytes
	 * @throws RuntimeException if image generation fails
	 */
	public static byte[] generateImage(String text) {
		int w = 225, h = 50;
		BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

		g.setColor(Color.white);
		g.fillRect(0, 0, w, h);
		g.setFont(new Font("Serif", Font.PLAIN, 32));
		g.setColor(Color.blue);
		int start = 10;
		byte[] bytes = text.getBytes();

		Random random = new Random();
		int letterWidth = w/bytes.length;
		for (int i = 0; i < bytes.length; i++) {
			g.setColor(new Color(random.nextInt(255), random.nextInt(255), random.nextInt(255)));
			g.drawString(new String(new byte[] { bytes[i] }), start + (i * letterWidth), (int) (Math.random() * h/2 +h/2 ));
		}
		g.setColor(Color.white);
		for (int i = 0; i < 6; i++) {
			g.drawOval((int) (Math.random() * 160), (int) (Math.random() * 10), 30, 30);
		}

		g.setStroke(new BasicStroke(2, 2, 2));
		for (int i = 0; i < 2; i++) {
			g.setColor(new Color(random.nextInt(255), random.nextInt(255), random.nextInt(255)));
			g.drawLine(0, random.nextInt(50), 225, random.nextInt(50));

		}
		g.dispose();
		
		ByteArrayOutputStream arrayOutputStream = new ByteArrayOutputStream();
		try {
			ImageIO.write(image, "png", arrayOutputStream);
			return arrayOutputStream.toByteArray();
		} catch (Exception e) {
			throw new RuntimeException(e);
		}

	}
}