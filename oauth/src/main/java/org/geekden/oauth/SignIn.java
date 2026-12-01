package org.geekden.oauth;

import java.util.Map;

import io.vertx.ext.web.RoutingContext;

/**
 * How the user proves who they are while an MCP client waits for authorization. Once they have,
 * the sign-in hands its {@link Grant} to {@link AuthorizationServer#complete}.
 *
 * <p>A sign-in that asks the user for something, such as a password, serves its own route to
 * receive the answer, recovering the request it carried along with
 * {@link AuthorizationServer#request}.
 */
public interface SignIn {

  /**
   * Asks the user to sign in, carrying the client's authorization request along, sealed. Called
   * on the event loop, so it must not block.
   */
  void begin(RoutingContext context, AuthorizationRequest request) throws Exception;

  /**
   * Renews a grant from the credential its refresh token carries, throwing if that credential is
   * no longer accepted. Called on a worker thread, so it may block.
   */
  Grant refresh(RoutingContext context, Map<String, Object> credential) throws Exception;
}
