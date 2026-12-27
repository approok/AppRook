/**
 * Shared helpers for identifiers, file access, networking and startup output.
 * {@link com.approok.core.utils.AppRookUUID} generates identifiers without a running
 * application context. Existing callers can continue to use {@link com.approok.core.utils.WiUUID}.
 * {@snippet :
 * import com.approok.core.utils.AppRookUUID;
 *
 * String requestId = AppRookUUID.randomUUID().toString();
 * }
 */
package com.approok.core.utils;
