/**
 * Route registration and matching for HTTP servers and gateways. Install handlers
 * before opening the listener. Use {@link com.approok.web.http.route.HttpRoute#whenApplied()}
 * to observe the latest registration change.
 * {@snippet :
 * import com.approok.web.HttpUtil;
 * import com.approok.web.http.route.HttpRouter;
 * import io.netty.handler.codec.http.HttpMethod;
 * import io.netty.handler.codec.http.HttpResponseStatus;
 *
 * static void register(HttpRouter router) {
 *     var route = router.route(HttpMethod.GET, "/status");
 *     route.handler(context -> HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, "ready"));
 *     route.whenApplied().onFailure(System.err::println);
 * }
 * }
 */
package com.approok.web.http.route;
