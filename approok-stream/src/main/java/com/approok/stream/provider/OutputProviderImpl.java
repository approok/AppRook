package com.approok.stream.provider;

import java.util.ArrayList;

import com.approok.security.Cipher;

/**
 * Output provider with an initially empty list of destinations. Add targets before sending
 * a transfer through the provider.
 */
public class OutputProviderImpl extends AbstractOutputProvider {

	/**
	 * Creates a provider with shared transfer options.
	 *
	 * @param cipher cipher setting retained by the provider, or {@code null} if none is supplied
	 * @param compress compression flag retained by the provider
	 */
	public OutputProviderImpl(Cipher cipher,boolean compress) {
		super(cipher,compress);
		this.outputs= new ArrayList<OutputTarget<?>>();
	}

	
}
