package com.approok.web;



/** HTTP method identifiers used by controller annotations and request settings. */
public enum HttpMethod {
	
    /** Options. */
    OPTIONS("OPTIONS"),
    /** Get. */
    GET("GET"),
    /** Head. */
    HEAD("HEAD"),
    /** Post. */
    POST("POST"),
    /** Put. */
    PUT("PUT"),
    /** Delete. */
    DELETE("DELETE"),
    /** Trace. */
    TRACE("TRACE"),
    /** Connect. */
    CONNECT("CONNECT"),
    /** Patch. */
    PATCH("PATCH"),
    /** Propfind. */
    PROPFIND("PROPFIND"),
    /** Proppatch. */
    PROPPATCH("PROPPATCH"),
    /** Mkcol. */
    MKCOL("MKCOL"),
    /** Copy. */
    COPY("COPY"),
    /** Move. */
    MOVE("MOVE"),
    /** Lock. */
    LOCK("LOCK"),
    /** Unlock. */
    UNLOCK("UNLOCK"),
    /** Mkcalendar. */
    MKCALENDAR("MKCALENDAR"),
    /** Version control. */
    VERSION_CONTROL("VERSION_CONTROL"),
    /** Report. */
    REPORT("REPORT"),
    /** Checkin. */
    CHECKIN("CHECKIN"),
    /** Checkout. */
    CHECKOUT("CHECKOUT"),
    /** Uncheckout. */
    UNCHECKOUT("UNCHECKOUT"),
    /** Mkworkspace. */
    MKWORKSPACE("MKWORKSPACE"),
    /** Update. */
    UPDATE("UPDATE"),
    /** Label. */
    LABEL("LABEL"),
    /** Merge. */
    MERGE("MERGE"),
    /** Baseline control. */
    BASELINE_CONTROL("BASELINE_CONTROL"),
    /** Mkactivity. */
    MKACTIVITY("MKACTIVITY"),
    /** Orderpatch. */
    ORDERPATCH("ORDERPATCH"),
    /** Acl. */
    ACL("ACL"),
    /** Search. */
    SEARCH("SEARCH");
	
	/** Cached array of declared constants in declaration order. */
	public static final HttpMethod[] VALUES = HttpMethod.values();

	/** Method name exposed to routing and configuration code. */
	public final String value;

	HttpMethod(String value) {
		this.value = value;
	}

	/**
	 * Resolves a known method name without regard to case.
	 *
	 * @param value HTTP method name
	 * @return matching method
	 * @throws IllegalArgumentException if the method name is unrecognized
	 */
	public static HttpMethod of(String value) {
		for (HttpMethod method : VALUES) {
			if (method.value.equalsIgnoreCase(value)) {
				return method;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate HttpMethod for the value [" + value + "].");
	}

}
