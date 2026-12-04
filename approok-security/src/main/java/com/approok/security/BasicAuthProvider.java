package com.approok.security;

import javax.naming.OperationNotSupportedException;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/**
 * Uses the inherited username/password authentication contract. Initialization has no
 * provider-specific resources and token validation reports an unsupported operation.
 */
public class BasicAuthProvider extends AbstractAuthProvider {

	/** Creates a basic auth provider with default field values. */
	public BasicAuthProvider() {
	}

	@Override
	public void initProvider() throws Exception {

	}

	@Override
	public void verifyToken(String token, Handler<AsyncResult<Token>> handler) {
		handler.handle(Future.failedFuture(new OperationNotSupportedException()));
	}

}
