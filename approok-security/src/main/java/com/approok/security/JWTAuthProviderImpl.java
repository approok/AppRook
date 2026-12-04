package com.approok.security;

/**
 * Concrete signed-token provider initialized through the factory methods on
 * {@link AbstractJWTAuthProvider}. Attach the managed-token cache before using managed operations.
 */
public class JWTAuthProviderImpl extends AbstractJWTAuthProvider {

    /** Creates a JWT auth provider with default field values. */
    public JWTAuthProviderImpl() {
    }

}
