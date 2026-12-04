/**
 * Callback-based results for cache, networking and service APIs. A producer settles a
 * {@link com.approok.core.async.Promise} once. Consumers register on its future. The
 * standard implementation delivers callbacks inline, including ones added after completion.
 * {@snippet :
 * import com.approok.core.async.Promise;
 *
 * Promise<String> ready = Promise.promise();
 * ready.future().onSuccess(System.out::println);
 * ready.complete("ready");
 * }
 */
package com.approok.core.async;
