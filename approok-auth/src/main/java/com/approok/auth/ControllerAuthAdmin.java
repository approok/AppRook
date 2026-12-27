package com.approok.auth;

import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

import com.approok.cache.AppRookCache;
import com.approok.cache.QueueEntry;
import com.approok.cache.SystemCache;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.security.Token;
import com.approok.security.type.TokenStatus;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;

import io.netty.handler.codec.http.HttpResponseStatus;

/** Handles administrative inspection and removal of managed token state. */
@Service(rootPath = "admin", version = "5.8.3")
public class ControllerAuthAdmin extends AbstractController {

	/** Creates a controller auth admin with default field values. */
	public ControllerAuthAdmin() {
	}

	/**
	 * Lists managed token records for the administration request.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "getTokens",authorities = "PATH")
	public void getTokens(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();
		try {

			JsonArray result = new JsonArray();
			List<Token> tokens = doGetTokenFilter(response, routingContext.params());
			for (Token tokenVal : tokens) {
				JsonObject tokenObj = new JsonObject();
				tokenObj.put("id", tokenVal.getId());
				tokenObj.put("userId", tokenVal.getClaimAsJsonObject().getString("userId"));
				tokenObj.put("issuer", tokenVal.getIssuer());
				tokenObj.put("issuedAt", tokenVal.getIssuedAt());
				tokenObj.put("expiresAt", tokenVal.getExpiresAt());
				tokenObj.put("status", tokenVal.getStatus());
				tokenObj.put("useCount", tokenVal.getUseCount());
				tokenObj.put("alg", tokenVal.getAlg());
				tokenObj.put("cty", tokenVal.getCty());
				tokenObj.put("typ", tokenVal.getTyp());
				result.add(tokenObj);
			}

			HttpUtil.endResponse(response, HttpResponseStatus.OK, result);

		} catch (JsonDecodeException e) {
			HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);

		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);

		}
	}

	/**
	 * Processes the request to remove matching token records.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "killTokens",authorities = "PATH")
	public void killTokens(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();
		try {
			AppRookCache<QueueEntry<Token>> activeTokens = application().caching()
					.queueCache(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_MANAGED_TOKENS);

			List<Token> tokens = doGetTokenFilter(response, routingContext.params());
			if (tokens != null) {
				tokens = tokens.stream().filter(p -> p.getStatus() != TokenStatus.DELETED).collect(Collectors.toList());
			}
			for (Token tokenVal : tokens) {
				tokenVal.setStatus(TokenStatus.DELETED);
				activeTokens.put(tokenVal.getId(), QueueEntry.create(System.nanoTime(), tokenVal));
			}

			HttpUtil.endResponse(response, HttpResponseStatus.OK, tokens.size() + " Tokens was deleted.");

		} catch (JsonDecodeException e) {
			HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);

		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);

		}
	}

	private List<Token> doGetTokenFilter(HttpServerResponse response, Map<String, String> params) {
		AppRookCache<QueueEntry<Token>> activeTokens = application().caching()
				.queueCache(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_MANAGED_TOKENS);

		if (activeTokens != null) {
			List<Token> tokens = null;
			List<Entry<Object, QueueEntry<Token>>> query = null;

			if (params != null) {
				if (params.containsKey("id")) {
					tokens = activeTokens.localQuery((k, v) -> v.getValue().getId().equals(params.get("id"))).stream()
							.map(m -> m.getValue().getValue()).collect(Collectors.toList());
				} else {

					query = activeTokens.localQuery(new BiPredicate<Object, QueueEntry<Token>>() {

						@Override
						public boolean test(Object t, QueueEntry<Token> v) {
							String id = params.get("id");
							String userId = params.get("userId");
							String status = params.get("status");
							long issueAtBegin = -1;
							long issueAtEnd = -1;
							if (params.containsKey("issuedAt")) {
								try {
									String[] issueAtPart = params.get("issuedAt").split("-");
									if (issueAtPart.length == 2) {
										issueAtBegin = Long.valueOf(issueAtPart[0]);
										issueAtEnd = Long.valueOf(issueAtPart[1]);
									} else {
										HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
									}
								} catch (NumberFormatException e) {
									HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
								} catch (Exception e) {
									HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);
								}
							}
							return (id == null || v.getValue().getId().equals(params.get("userId")))
									&& (userId == null
											|| v.getValue().getClaimAsJsonObject().getString("userId").equals(userId))
									&& (issueAtBegin == -1 || (v.getValue().getIssuedAt().toInstant()
											.toEpochMilli() >= issueAtBegin
											&& v.getValue().getIssuedAt().toInstant().toEpochMilli() <= issueAtEnd))
									&& (status == null || v.getValue().getStatus().toString().equals(status));
						}
					});

				}

			}

			if (query != null) {
				tokens = query.stream().map(m -> m.getValue().getValue()).collect(Collectors.toList());
			}

			return tokens;
		} else {
			return null;
		}

	}

	@Override
	public AuthApplication application() {
		return (AuthApplication) super.application();
	}

}
