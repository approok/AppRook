package examples;

import com.approok.security.AbstractJWTAuthProvider;

/** Example signed-token provider using the shared repository password verification. */
public class CustomJwtAuthProvider extends AbstractJWTAuthProvider {

    /** Creates a custom JWT auth provider with default field values. */
    public CustomJwtAuthProvider() {
    }
}
