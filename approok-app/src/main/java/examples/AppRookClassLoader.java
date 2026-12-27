package examples;

/**
 * AppRook name for the {@link WiClassLoader} example. Use the inherited
 * {@link WiClassLoader#loadClass(String, String)} with a trusted local class
 * file and its binary name. Use a fresh loader to define the same name again.
 *
 * @since 1.0.0
 */
public class AppRookClassLoader extends WiClassLoader {

    /** Creates a loader with the same defaults as {@link WiClassLoader}. */
    public AppRookClassLoader() {
    }
}
