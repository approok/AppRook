package com.approok.web.http;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.approok.core.buffer.Buffer;
import com.approok.web.HttpUtil;
import com.approok.web.config.HttpSecurityConfig;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.util.ReferenceCountUtil;

/**
 * HTTP pipeline handler for request restrictions configured with {@link HttpSecurityConfig}. It may terminate an HTTP request before routing.
 */
public class HttpSecurityHandler extends SimpleChannelInboundHandler<HttpObject> {

	private final HttpSecurityConfig conf;

	/**
	 * Creates a HTTP security handler with the supplied configuration.
	 *
	 * @param conf configuration for this operation
	 */
	public HttpSecurityHandler(HttpSecurityConfig conf) {
		this.conf = conf;
	}

	@Override
	protected void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {

		if (msg instanceof HttpRequest m) {
			if (conf.getAuthHeaders() != null) {

				if (!checkCutomAuthHeaders(m.headers())) {
					HttpUtil.endWithErrorMessage(ctx, conf.getAuthHeaderMessage(), HttpResponseStatus.FORBIDDEN);
					ctx.pipeline().remove("requestHandler");
					return;
				}

				if (conf.isXssFilterEnabled()) {
					if (!checkRequestForXss(m)) {
						HttpUtil.endWithErrorMessage(ctx, conf.getBlockedMessage(), HttpResponseStatus.FORBIDDEN);
						ctx.pipeline().remove("requestHandler");
						return;
					}

				}
			}

		} else if (msg instanceof HttpContent m) {
			if (conf.isXssFilterEnabled() && conf.getBodyXssFilters() != null && conf.getBodyXssFilters().length > 0) {
				if (!checkHttpContentForXss(m)) {
					HttpUtil.endWithErrorMessage(ctx, conf.getBlockedMessage(), HttpResponseStatus.FORBIDDEN);
					ctx.pipeline().remove("requestHandler");
					return;
				}
			}
		}

		ReferenceCountUtil.retain(msg);
		ctx.fireChannelRead(msg);

	}

	private boolean checkRequestForXss(HttpRequest request) {

		String params = request.params().toString().replace(" ", "");

		for (Pattern pattern : conf.getUrlXssPatterns()) {
			Matcher matcher = pattern.matcher(params);
			if (matcher.find()) {
				return false;
			}
		}

		String headers = request.headers().toString().replace(" ", "");

		for (Pattern pattern : conf.getHeaderXssPatterns()) {
			Matcher matcher = pattern.matcher(headers);
			if (matcher.find()) {
				return false;
			}
		}

		return true;
	}

	private boolean checkHttpContentForXss(HttpContent content) {
		String bodyAsString = Buffer.buffer(content.content()).toString();
		for (Pattern pattern : conf.getBodyXssPatterns()) {
			Matcher matcher = pattern.matcher(bodyAsString);
			if (matcher.find()) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Check custom auth headers
	 *
	 * @param httpHeaders HTTP headers for this operation
	 * @return whether the operation succeeded
	 */
	public boolean checkCutomAuthHeaders(HttpHeaders httpHeaders) {

		for (Map.Entry<String, List<String>> entry : conf.getAuthHeaders().entrySet()) {
			if (httpHeaders.contains(entry.getKey()) && entry.getValue().contains(httpHeaders.get(entry.getKey()))) {
				return true;
			}
		}

		return false;

	}

}
