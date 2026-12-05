# AppRookApplication

Source builds include `AppRookApplication` as a common base type for `EventBusApplication` and its subclasses. Declare variables or parameters as `AppRookApplication` when they receive one of these applications.

```java
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;

AppRookApplication application = new EventBusApplication("orders", AppRookConfig.defaultConfig());
application.<AppRookApplication>deploy(result -> {
    if (result.succeeded()) {
        result.result().logger().info("Application ready");
    }
});
```

For a custom subclass that directly extends `WiApplication`, import `AppRookApplication`, update the superclass declaration, and pass `AppRookConfig` to its constructor. Keep the existing generic bound on overrides of `deploy` and other public methods whose signatures refer to `WiApplication`.

Applications built against the Maven Central 0.1.0 artifact can continue using `WiApplication` with this source build. [Existing application lifecycle](../../../approok-core/src/main/java/com/approok/core/app/WiApplication.java) · [New base type](../../../approok-core/src/main/java/com/approok/core/app/AppRookApplication.java)
