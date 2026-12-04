package com.approok.examples.helloworld;

import com.approok.core.app.EventBusApplication;
import com.approok.examples.support.ExampleSupport;

/** Starts a local AppRook application, prints a greeting and shuts down. */
public final class HelloWorld {

    private HelloWorld() {
    }

    /**
     * Runs the lesson in Eclipse as a Java Application or from the command line.
     *
     * @param args unused
     * @throws Exception if the runtime fails to start or stop
     */
    public static void main(String[] args) throws Exception {
        var app = new EventBusApplication("hello-world", ExampleSupport.appRookConfig());
        try {
            ExampleSupport.deploy(app);
            System.out.println("Hello from AppRook! Application: " + app.name());
        } finally {
            ExampleSupport.shutdown(app);
        }
    }
}
