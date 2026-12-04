package examples;

import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/**
 * Demonstrates JSON array work scheduled on an application context, including delayed completion with a future.
 */
public class TestRxClass {

	private WiApplication context;

	/**
	 * Creates a helper using the runtime's scheduler.
	 *
	 * @param wiApplication application whose context runs the work
	 */
	public TestRxClass(WiApplication wiApplication) {
		this.setContext(wiApplication);

	}

	/**
	 * Handles the supplied a for this test rx class.
	 *
	 * @param a a for this operation
	 * @param b value to write
	 * @param handler callback that receives the long result or a reported failure
	 */
	public void calcVal(int a, int b, Handler<AsyncResult<Long>> handler) {

	}

	/**
	 * Schedules the addition of the integers from 0 through 99,999 to the supplied array.
	 *
	 * @param jsonObject mutable array updated from the application context
	 * @param handler callback parameter reserved by the example
	 */
	public void putItem(JsonArray jsonObject, Handler<AsyncResult<JsonObject>> handler) {

		getContext().runOnContext(h -> {
			System.out.println(Thread.currentThread().getName());
			for (int i = 0; i < 100000; i++) {
				jsonObject.add(i);
			}
		});

		// handler.handle(Future.succeededFuture(jsonObject ));
	}

	/**
	 * Adds an item from a timer task after a two-second delay. The future completes once the
	 * item is inserted. Keep the array available and avoid concurrent mutation while it is pending.
	 *
	 * @param jsonObject mutable target array
	 * @param a integer to append
	 * @return future for completion of the timer task
	 */
	public Future<Void> putItem(JsonArray jsonObject, int a) {

		Promise<Void> promise = Promise.promise();
		
		getContext().timer(ca->{

			jsonObject.add(a);
			promise.complete();
		}, 2000);
		

		return promise.future();
		
	}
	

	/** {@return the hosting AppRook context} */
	public WiApplication getContext() {
		return context;
	}

	/**
	 * Sets the hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 */
	public void setContext(WiApplication context) {
		this.context = context;
	}

}
