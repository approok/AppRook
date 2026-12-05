package com.approok.management;

import static com.approok.management.ManagementUserRepository.ADMIN_AUTHORITY;

import com.approok.core.json.Json;
import com.approok.core.telemetry.StreamTransferDiagnostics;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Read-only observations from socket stream senders hosted in this Management process. */
@Service(rootPath = "stream", version = "1.0.0")
public final class ControllerStream extends AbstractController {
    private final int refreshIntervalMs;

    ControllerStream(int refreshIntervalMs) {
        this.refreshIntervalMs = refreshIntervalMs;
    }

    /**
     * Returns process-local counters and recent acknowledgement outcomes to administrators.
     * @param context authorized Management request
     */
    @ServiceMethod(method = HttpMethod.GET, path = "transfers", authorities = ADMIN_AUTHORITY)
    public void transfers(HttpRoutingContext context) {
        context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        var response = new Response(refreshIntervalMs, StreamTransferDiagnostics.snapshot());
        HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(response));
    }

    private record Response(int refreshIntervalMs, @JsonUnwrapped StreamTransferDiagnostics.Snapshot snapshot) {}
}
