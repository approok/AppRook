package com.approok.stream.provider;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.Arguments;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.utils.UtilCompress;
import com.approok.core.utils.WiUUID;
import com.approok.security.Cipher;
import com.approok.security.utils.UtilAES;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.type.OutputTargetStatus;

/**
 * Combines target initialization, writes, and close with AppRook futures. A provider
 * tracks the active link for transfer callbacks. Submit one link at a time per provider.
 */
public abstract class AbstractOutputProvider implements OutputProvider {

	/** Default compression setting applied by the output provider. */
	public static final boolean DEFALUT_DECOMPRESS_BUFFER = true;

	private boolean useCompress = DEFALUT_DECOMPRESS_BUFFER;

	private Handler<ChainLink> onChainLinkTransferComplated;

	private Handler<ChainLink> onChainTransferComplated;

	/** Outputs. */
	protected List<OutputTarget<?>> outputs;
	private Cipher cipher;
	private SecretKey sessionKey;
	private IvParameterSpec sessionIv;

	@JsonIgnore
	private Handler<Throwable> onExceptionCaught;

	/** Util AES. */
	protected UtilAES mUtilAES;

	private ChainLink currentChainLink;

	/** Completed targets. */
	@JsonIgnore
	protected AtomicInteger mCompletedTargets = new AtomicInteger(0);

	/**
	 * Creates an output provider with the supplied cipher and chunk compression setting.
	 *
	 * @param cipher cipher for this operation
	 * @param compress chunk compression setting
	 */
	public AbstractOutputProvider(Cipher cipher, boolean compress) {
		try {
			setUseCompress(compress);
			if (cipher != null) {
				this.mUtilAES = UtilAES.create(UtilAES.AES_CBC_PKCS5Padding);
				setCipher(cipher);
				cipher.init("RSA", null);
				setSessionKey(UtilAES.generateKey(WiUUID.randomUUID().toString(), WiUUID.randomUUID().toString()));
				setSessionIv(UtilAES.generateIv());
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	@Override
	public OutputProvider addOutputTarget(OutputTarget<?> target) {
		getOutputs().add(target);
		return this;
	}

	@Override
	public boolean removeOutputTarget(OutputTarget<?> target) {
		return getOutputs().remove(target);
	}

	@SuppressWarnings("rawtypes")
	@Override
	public Future<Void> initOutputs(String chainId) {
		Promise<Void> promise = Promise.promise();
		try {
			ArrayList<Future> initFutures = new ArrayList<>();
			for (OutputTarget<?> outputTarget : outputs) {
				if (outputTarget.getStatus() == OutputTargetStatus.CREATED && chainId.equals(outputTarget.getChainId())) {
					
					Future<?> initFuture = outputTarget.init();

					initFuture.onSuccess(hndlrComplete -> {
						outputTarget.onChainLinkTransferComplated(hndlrTrfComp -> {
							mCompletedTargets.incrementAndGet();
							if (mCompletedTargets.get() == outputs.size()) {
								mCompletedTargets.set(0);
								if (currentChainLink.isChainComplated()) {
									if (onChainTransferComplated != null) {
										onChainTransferComplated.handle(currentChainLink);
									}
								}
								if (onChainLinkTransferComplated != null) {
									onChainLinkTransferComplated.handle(currentChainLink);
								}
							}
						});
						
					}).onFailure(f -> {
						if(outputTarget.onTransferException()!= null) {
							outputTarget.onTransferException().handle(f);
						}
					});

					initFutures.add(initFuture);
				}
			}
			Futures.join(initFutures.toArray(new Future[0])).onSuccess(h -> {
				promise.tryComplete(null);
            }).onFailure(f -> {
                promise.tryFail(f);
                if (onExceptionCaught != null) {
					onExceptionCaught.handle((Throwable) f);
				} else {
					System.err.println("An error ocurred when the OutputTarget initializing -> ");
					((Throwable) f).printStackTrace();
				}
            });
		} catch (Exception e) {
			e.printStackTrace();
			promise.tryFail(e);
		}
		return promise;

	}

	@Override
	public Future<Void> close(ChainLink chainLink) {
		Promise<Void> promise = Promise.promise();
        try {
		@SuppressWarnings("rawtypes")
		ArrayList<Future> closeFutures = new ArrayList<>();
		for (OutputTarget<?> outputTarget : outputs) {
			if (chainLink!= null && outputTarget.getStatus() == OutputTargetStatus.READY && chainLink.getChainId().equals(outputTarget.getChainId())) {
				closeFutures.add(outputTarget.close());
			}
		}
		Futures.join(closeFutures.toArray(new Future[0])).onSuccess(h -> {
			promise.tryComplete(null);
		}).onFailure(f -> {
			promise.tryFail((Throwable) f);
		});
        } catch (Exception error) { promise.tryFail(error); }
        return promise;

	}

	@Override
	public Future<ChainLink> write(ChainLink chainLink) {
		Promise<ChainLink> promise = Promise.promise();
		@SuppressWarnings("rawtypes")
		ArrayList<Future> writeFutures = new ArrayList<>();
        try {
        currentChainLink = chainLink;
		for (OutputTarget<?> outputTarget : outputs) {
			if (outputTarget.getStatus() == OutputTargetStatus.READY && chainLink.getChainId().equals(outputTarget.getChainId())) {

				if (getCipher() != null) {
					try { 
						if (outputTarget instanceof SocketOutputTarget) {

							byte[] encoded = mUtilAES.encrypt(UtilAES.AES_CBC_PKCS5Padding, chainLink.getPayload().getBytes(), getSessionKey(), getSessionIv());
							chainLink.setPayload(Buffer.buffer(encoded));
						}

						if (outputTarget instanceof FileOutputTarget) {

							if (chainLink.getChainInfo().containsKey("data")) {

								Arguments.checkIfNull(chainLink.getChainInfo().getJsonObject("data").getString("KEY"), "KEY not found");
								Arguments.checkIfNull(chainLink.getChainInfo().getJsonObject("data").getString("IV"), "IvParameterSpec (IV) not found");

								String rawKey = chainLink.getChainInfo().getJsonObject("data").getString("KEY");
								String rawIv = chainLink.getChainInfo().getJsonObject("data").getString("IV");

								this.sessionIv = new IvParameterSpec(Base64.getDecoder().decode(rawIv));
								byte[] sessionKeyBuff = getCipher().decrypt(Base64.getDecoder().decode(rawKey));
								sessionKey = new SecretKeySpec(sessionKeyBuff, "AES");

							}

							byte[] decoded = mUtilAES.decrypt(UtilAES.AES_CBC_PKCS5Padding, chainLink.getPayload().getBytes(), getSessionKey(), sessionIv);

							if (useCompress()) {
								Buffer buff = Buffer.buffer(UtilCompress.decompress(decoded));
								System.out.println(buff.length());
								chainLink.setPayload(buff);
							} else {
								chainLink.setPayload(Buffer.buffer(decoded));
							}

						}

					} catch (Exception e) {
						e.printStackTrace();
                        promise.tryFail(e);
                        return promise;
					}
				}

				writeFutures.add(outputTarget.write(chainLink).onFailure(f -> {
					if (onExceptionCaught != null) {
						onExceptionCaught.handle(f);
					}
				}));
			}
		}
		Futures.join(writeFutures.toArray(new Future[0]))
                .onSuccess(ignored -> promise.tryComplete(chainLink)).onFailure(promise::tryFail);
        } catch (Exception error) { promise.tryFail(error); }

		return promise;

	}

	@Override
	public List<OutputTarget<?>> getOutputs() {
		return outputs;
	}

	/**
	 * Adds the supplied target to this output provider.
	 *
	 * @param outputTarget output target for this operation
	 */
	public void addTarget(OutputTarget<?> outputTarget) {
		this.outputs.add(outputTarget);
	}

	@Override
	public Handler<Throwable> onExceptionCaught() {
		return onExceptionCaught;
	}

	@Override
	public void onExceptionCaught(Handler<Throwable> handler) {
		this.onExceptionCaught = handler;
	}

	@Override
	public Cipher getCipher() {
		return cipher;
	}

	@Override
	public void setCipher(Cipher cipher) {
		this.cipher = cipher;
	}

	@Override
	public SecretKey getSessionKey() {
		return sessionKey;
	}

	@Override
	public void setSessionKey(SecretKey sessionKey) {
		this.sessionKey = sessionKey;
	}

	@Override
	public boolean useCompress() {
		return useCompress;
	}

	@Override
	public void setUseCompress(boolean useCompress) {
		this.useCompress = useCompress;
	}

	@Override
	public IvParameterSpec getSessionIv() {
		return sessionIv;
	}

	@Override
	public void setSessionIv(IvParameterSpec sessionIv) {
		this.sessionIv = sessionIv;
	}

	@Override
	public Handler<ChainLink> onChainLinkTransferComplated() {
		return onChainLinkTransferComplated;
	}

	@Override
	public void onChainLinkTransferComplated(Handler<ChainLink> handler) {
		onChainLinkTransferComplated = handler;

	}

	/** {@return the current chain link} */
	public ChainLink getCurrentChainLink() {
		return currentChainLink;
	}

	/**
	 * Sets the current chain link.
	 *
	 * @param currentChainLink new current chain link
	 */
	public void setCurrentChainLink(ChainLink currentChainLink) {
		this.currentChainLink = currentChainLink;
	}

	@Override
	public Handler<ChainLink> onChainTransferComplated() {
		return onChainTransferComplated;
	}

	@Override
	public void onChainTransferComplated(Handler<ChainLink> onChainTransferComplated) {
		this.onChainTransferComplated = onChainTransferComplated;
	}

}
