package com.approok.core.async;

import com.approok.core.Context;

/**
 * Writable future whose {@link #future()} method returns this same object. Its
 * {@link #handle(AsyncResult)} method can forward the outcome of a callback into the
 * promise. Repeated notifications preserve the first outcome.
 * @param <T> success type
 */
public class PromiseImpl<T> extends FutureImpl<T> implements Promise<T>, Listener<T> {

	private final Listeners<T> listeners = new Listeners<>();
	private final Handler<Promise<T>> handler;
	private boolean started;

	/** Creates a pending promise with no deferred producer. */
	public PromiseImpl() {
		this(null);
	}

	/**
	 * Creates a promise whose producer can be started once on a context or by a {@link Futures} aggregate.
	 * @param handler deferred producer, or null to complete the promise externally
	 */
	public PromiseImpl(Handler<Promise<T>> handler) {
		this.handler = handler;
		// Keep the legacy listener collection connected without retaining the
		// future's normal callbacks after completion.
		addListener(new Listener<T>() {
			@Override public void onSuccess(T value) {
				try { listeners.onSuccess(value); }
				finally { listeners.clear(); }
			}
			@Override public void onFailure(Throwable failure) {
				try { listeners.onFailure(failure); }
				finally { listeners.clear(); }
			}
		});
	}

	/**
	 * Forwards a successful or failed result, ignoring a pending result.
	 * @param ar non-null asynchronous outcome
	 */
	public void handle(AsyncResult<T> ar) {
		if (ar.succeeded()) {
			onSuccess(ar.result());
		} else if (ar.failed()) {
			onFailure(ar.cause());
		}
	}

	@Override
	public void onSuccess(T value) {
		tryComplete(value);
	}

	@Override
	public void onFailure(Throwable failure) {
		tryFail(failure);
	}

	@Override
	public Future<T> future() {
		return this;
	}


	@Override
	public Listeners<T> getListeners() {
		return listeners;
	}

	/** {@inheritDoc} */
	@Override
	public void tryCompleteOnContext(Context context) {
		if (claimStart()) {
			try {
				context.runOnContext(ignored -> runProducer());
			} catch (RuntimeException failure) {
				tryFail(failure);
			}
		}
	}

	/**
	 * Starts the producer on the current thread if no starter has claimed it. Aggregates call
	 * this after registering listeners.
	 */
	void start() {
		if (claimStart()) runProducer();
	}

	/**
	 * Claims the producer for the first starter if the promise is pending and has a producer.
	 *
	 * @return whether this caller acquired the right to start the producer
	 */
	private synchronized boolean claimStart() {
		if (started || handler == null || isComplated()) return false;
		started = true;
		return true;
	}

	/** Invokes the claimed producer while pending and attempts to fail the promise if it throws. */
	private void runProducer() {
		if (isComplated()) return;
		try {
			handler.handle(this);
		} catch (Throwable failure) {
			tryFail(failure);
		}
	}

}
