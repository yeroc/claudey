package org.geekden.oauth;

import java.util.function.Predicate;

import io.vertx.core.Handler;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;

/**
 * An MCP endpoint published as an OAuth 2.0 protected resource, per RFC 9728.
 *
 * <p>Callers without a bearer token are challenged with the location of the resource's metadata,
 * which names the authorization server they should obtain a token from. That metadata lives at a
 * well-known path derived from the resource's own path, so each endpoint on this host describes
 * itself and they need not share an authorization server.
 */
public final class ProtectedResource {

  public static final String WELL_KNOWN_PREFIX = "/.well-known/oauth-protected-resource";

  private static final String WWW_AUTHENTICATE = "WWW-Authenticate";
  private static final String BEARER_PREFIX = "Bearer ";

  private ProtectedResource() {
  }

  /** The metadata path for a resource, e.g. {@code /mcp/health} to {@code /.well-known/...}. */
  public static String metadataPath(String resourcePath) {
    return WELL_KNOWN_PREFIX + resourcePath;
  }

  /** The {@code WWW-Authenticate} value that sends a caller to the resource's metadata. */
  public static String challenge(RoutingContext context, String resourcePath) {
    return "Bearer resource_metadata=\"" + BaseUrl.of(context) + metadataPath(resourcePath) + "\"";
  }

  /**
   * Refuses unauthenticated requests with a challenge naming the resource metadata, rather than
   * letting them reach the endpoint and fail as an ordinary error.
   */
  public static Handler<RoutingContext> requireBearerToken(String resourcePath,
      Predicate<String> valid) {
    return context -> {
      String header = context.request().getHeader(HttpHeaders.AUTHORIZATION);
      boolean present = header != null
          && header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())
          && valid.test(header.substring(BEARER_PREFIX.length()).trim());

      if (present) {
        context.next();
        return;
      }

      context.response()
          .setStatusCode(401)
          .putHeader(WWW_AUTHENTICATE, challenge(context, resourcePath))
          .end();
    };
  }

  /** Serves the resource's metadata document. */
  public static Handler<RoutingContext> metadata(String resourcePath, String authorizationServer) {
    return context -> {
      String base = BaseUrl.of(context);
      JsonObject document = new JsonObject()
          .put("resource", base + resourcePath)
          .put("authorization_servers", new JsonArray().add(base + authorizationServer))
          .put("bearer_methods_supported", new JsonArray().add("header"));

      context.response()
          .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
          .end(document.encode());
    };
  }
}
