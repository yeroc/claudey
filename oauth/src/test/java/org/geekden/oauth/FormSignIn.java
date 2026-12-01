package org.geekden.oauth;

import java.util.Map;

import io.vertx.core.Handler;
import io.vertx.core.http.HttpHeaders;
import io.vertx.ext.web.RoutingContext;

/**
 * Signs the user in by the name entered on a form, the way a password sign-in carries the sealed
 * request through its page and submits it back. Renewals are refused for {@link #REVOKED}.
 */
final class FormSignIn implements SignIn {

  static final String USER = "user";
  static final String REQUEST = "request";
  static final String REVOKED = "revoked";
  static final long ACCESS_SECONDS = 3600;

  @Override
  public void begin(RoutingContext context, AuthorizationRequest request) {
    context.response()
        .putHeader(HttpHeaders.CONTENT_TYPE, "text/html; charset=UTF-8")
        .end("""
            <form method="post">
              <input type="hidden" name="request" value="%s">
              <input type="text" name="user">
            </form>""".formatted(request.sealed()));
  }

  @Override
  public Grant refresh(RoutingContext context, Map<String, Object> credential) {
    String user = String.valueOf(credential.get(USER));
    if (REVOKED.equals(user)) {
      throw new IllegalStateException(user + " may no longer sign in.");
    }
    return grant(user);
  }

  /** Completes the authorization for the user named on the submitted form. */
  Handler<RoutingContext> submit(AuthorizationServer server) {
    return context -> {
      AuthorizationRequest request;
      try {
        request = server.request(context.request().getFormAttribute(REQUEST));
      } catch (Seal.InvalidSealException e) {
        context.response().setStatusCode(400).end(e.getMessage());
        return;
      }
      server.complete(context, request, grant(context.request().getFormAttribute(USER)));
    };
  }

  private static Grant grant(String user) {
    Map<String, Object> credential = Map.of(USER, user);
    return new Grant(credential, credential, ACCESS_SECONDS);
  }
}
