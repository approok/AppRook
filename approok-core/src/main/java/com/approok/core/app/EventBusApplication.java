package com.approok.core.app;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.type.NodeType;

import java.util.Map;

/**
 * AppRook application whose services are exposed over the event bus. Construct with
 * the desired runtime settings and wait for {@link #deploy} to complete before using
 * services from the context.
 */
public class EventBusApplication extends AppRookApplication {

	private static final long serialVersionUID = 1L;

	/**
	 * Creates an application with the supplied name and initial runtime settings.
	 * @param name application name
	 * @param appRookConfig configuration for execution pools and services
	 */
	public EventBusApplication(String name, AppRookConfig appRookConfig) {
		super(name, appRookConfig);
	}

	/**
	 * Creates an application with the supplied name and initial runtime settings.
	 * @param name application name
	 * @param wiLabsConfig configuration for execution pools and services
	 * @deprecated Use {@link #EventBusApplication(String, AppRookConfig)} for new configurations.
	 */
	@Deprecated
	public EventBusApplication(String name, WiLabsConfig wiLabsConfig) {
		super(name, wiLabsConfig);
	}

	@SuppressWarnings("unchecked")
	@Override
	public <T extends WiApplication> void deploy(Handler<AsyncResult<T>> handler) {
		super.deploy(handlerDeploy -> {
			if (handlerDeploy.succeeded()) {
				handler.handle(Future.succeededFuture((T) this));
			} else {
				handler.handle(Future.failedFuture(handlerDeploy.cause()));
			}

		});
	}

	@Override
	public void initAttributes(Map<String, Object> attributes) {
		attributes.put("hasHttpEndPoint", false);
	}

	@Override
	public NodeType nodeType() {
		return NodeType.EventBusApp;
	}

}
