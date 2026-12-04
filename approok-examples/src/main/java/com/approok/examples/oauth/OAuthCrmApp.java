package com.approok.examples.oauth;

import java.util.List;

import com.approok.app.AbstractApplication;
import com.approok.auth.OAuthConnectionsApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.http.HttpRoutingContext;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Runs the CRM example's issuer or API using the supplied AppRook JSON. */
public final class OAuthCrmApp extends AbstractApplication {

    /** Creates the example application that the launcher instantiates. */
    public OAuthCrmApp() {
    }
    /**
     * Starts the CRM issuer or resource server according to the supplied configuration.
     *
     * @param args the command-line arguments
     */
    public static void main(String[] args) {
        init(OAuthCrmApp.class, args);
    }

    @Override
    public void built(WiApplication app) {
        configureCustomers(app);
        super.built(app);
    }

    /**
     * Installs customer handlers and the optional browser workspace for the configured CRM
     * example.
     *
     * @param app the application used to look up runtime services
     */
    public static void configureCustomers(WiApplication app) {
        if (app.nodeType() == NodeType.RestAPIApp && app instanceof RestAPIApplication rest) {
            rest.setControllers(List.of(new Customers()));
            if (rest instanceof OAuthConnectionsApplication browser && rest.appConfig() != null
                    && Boolean.TRUE.equals(rest.appConfig().getBoolean("crmWorkspace"))) {
                var workspace = new CrmWorkspace();
                browser.setBrowserRoutes(router -> workspace.register(router, rest.getEndPointConfig().getRootPath()));
            }
        }
    }

    @Override
    public void deployed(WiApplication app) {
        System.out.println("Started " + app.name() + " (" + app.nodeType().value + ")");
    }

    @Override
    public void stop(Handler<AsyncResult<Void>> handler) {
        getApplication().stopApplication(handler);
    }

    @Override
    public void onBuildException(Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }

    /**
     * Demonstrates two customer routes for the example OAuth resource server.
     */
    @Service(rootPath = "customers", version = "1.0.0")
    public static final class Customers extends AbstractController {

        /** Creates the controller for the CRM example's customer routes. */
        public Customers() {
        }
        /**
         * Returns a sample customer list from the example API.
         *
         * @param context the HTTP request and response for this call
         */
        @ServiceMethod(method = HttpMethod.GET)
        public void list(HttpRoutingContext context) {
            HttpUtil.endResponse(context.response(), HttpResponseStatus.OK,
                    new JsonObject().put("customers", new JsonArray().add("sample-customer")));
        }

        /**
         * Returns a created response for the example customer endpoint.
         *
         * @param context the HTTP request and response for this call
         */
        @ServiceMethod(method = HttpMethod.POST)
        public void create(HttpRoutingContext context) {
            HttpUtil.endResponse(context.response(), HttpResponseStatus.CREATED);
        }
    }
}
