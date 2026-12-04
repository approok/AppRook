package com.approok.test1;

import java.io.Serializable;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;

/** Demonstrates worker-side errors delivered through a future or directly to a result handler. */
public class ExceptionCase implements Serializable {

	private static final long serialVersionUID = 3961844688415972933L;

	/** Creates the example runtime and submits two worker tasks that illustrate failed results. */
	public ExceptionCase() {

		EventBusApplication application = new EventBusApplication("exceptionCase", AppRookConfig.defaultConfig());

		/*
		 * test1(1);
		 * 
		 * try { test2(0); } catch (NullPointerException e) { e.printStackTrace(); }
		 * catch (ClassCastException e2) { e2.printStackTrace(); }
		 */

		asyncTest1(application, 2).onSuccess(os -> {
			System.out.println(os);

		}).onFailure(of -> {
			of.printStackTrace();

		}).onComplete(oc -> {

		});

		asyncTest2(application, "0", hndlr -> {

			if (hndlr.succeeded()) {

				System.out.println(hndlr.result());
			} else {

				if (hndlr.cause() instanceof NumberFormatException ne) {
					ne.getMessage();
				}

			}

		});

	}

	private void asyncTest2(EventBusApplication application, String param, Handler<AsyncResult<String>> handler) {

		application.runOnWorker(ra -> {

			try {

				if (Integer.valueOf(param) == 1) {
					handler.handle(Future.succeededFuture("ok"));
				} else {
					handler.handle(Future.failedFuture("fail"));
				}
			} catch (NumberFormatException e) {
				e.printStackTrace();
				handler.handle(Future.failedFuture("fail"));
			}

		});

	}

	private Future<String> asyncTest1(EventBusApplication application, int param) {

		Promise<String> promise = Promise.promise();

		application.runOnWorker(ra -> {

			try {
				if (param == 1) {
					promise.complete("test ");
				} else {
					promise.fail("olmasd�");
				}
			} catch (Exception e) {
				promise.fail(e);
			}

		});

		return promise;

	}

	private int test1(int param) {

		Object a = null;
		try {
			a = new String("");
			if (param == 2) {
				throw new Exception("test 1 message");
			}
			return 1;
		} catch (Exception e) {
			e.printStackTrace();
			return -1;
		} finally {
			return 1;
		}

	}

	private int test2(int param) throws NullPointerException, ClassCastException {

		String a = null;

		if (param == 2) {
			a = "";
			throw new NullPointerException("test 1 message");
		}

		return 1;

	}

	private int test3() {
		String a = "";
		return Integer.valueOf(a);
	}

}
