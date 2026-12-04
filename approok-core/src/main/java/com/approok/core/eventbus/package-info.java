/**
 * Topic-based messaging within a running application or cluster. Register a consumer
 * before issuing requests. A request selects one consumer and can carry a reply, while
 * publish sends a one-way message.
 * {@snippet :
 * import com.approok.core.eventbus.EventBus;
 * import com.approok.core.json.JsonObject;
 *
 * static void ping(EventBus bus) {
 *     bus.consumer("ping", message -> message.replySuccess(new JsonObject().put("ok", true)));
 *     bus.request("ping", new JsonObject(), reply -> {
 *         if (reply.succeeded()) {
 *             System.out.println(reply.getBodyAsJsonObject().getBoolean("ok"));
 *         }
 *     });
 * }
 * }
 */
package com.approok.core.eventbus;
