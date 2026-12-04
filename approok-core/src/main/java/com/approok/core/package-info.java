/**
 * The runtime context owns the scheduling and worker pools and exposes initialized
 * services such as the event bus and caches. Use the context supplied by a deployed
 * application. Schedule brief callbacks on the context pool and isolate blocking work
 * on the worker pool.
 * {@snippet :
 * import com.approok.core.Context;
 *
 * static long scheduleReminder(Context context) {
 *     return context.timer(ignored -> context.logger().info("Reminder"), 1_000);
 * }
 * }
 */
package com.approok.core;
