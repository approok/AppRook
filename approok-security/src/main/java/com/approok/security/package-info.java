/**
 * Authentication providers, signed token handling, and security settings. Configure a provider
 * before use and supply a user repository for password authentication. Token validation has both
 * an asynchronous outcome and a token validity flag.
 * {@snippet :
 * import com.approok.security.AuthProvider;
 *
 * static void inspect(AuthProvider verifier, String encodedToken) {
 *     verifier.verifyToken(encodedToken, outcome -> {
 *         if (outcome.succeeded() && outcome.result().isValid()) {
 *             System.out.println("Token accepted");
 *         }
 *     });
 * }
 * }
 */
package com.approok.security;
