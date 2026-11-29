package org.geekden.mcp.database.auth;

import io.vertx.core.Handler;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.geekden.oauth.AuthorizationServer;
import org.geekden.oauth.ProtectedResource;
import org.geekden.oauth.Seal;

/**
 * Publishes the MCP endpoint as an OAuth protected resource and serves the
 * authorization server MCP clients obtain its access tokens from, signing
 * users in with database credentials (see {@link JdbcSignIn}).
 * <p>
 * Nothing is stored: tokens carry the credentials, sealed with the key in
 * MCP_SEAL_KEY, or with a key generated at startup when it is not set (tokens
 * then stop working when the server restarts).
 */
@ApplicationScoped
public class AuthorizationRoutes {

  /** The MCP endpoint the tokens are issued for. */
  public static final String RESOURCE_PATH = "/mcp";

  private static final long SIGN_IN_FORM_LIMIT_BYTES = 64 * 1024;

  @ConfigProperty(name = "quarkus.http.host-enabled")
  boolean servesHttp;

  @Inject
  Instance<Seal> seal;

  /** The one key that seals tokens and the authorization server's other values. */
  @Produces
  @Singleton
  static Seal seal() {
    return SealKey.seal(System.getenv(SealKey.VARIABLE));
  }

  void mount(@Observes Router router) {
    // stdio and CLI modes open no port, so they need no key or routes
    if (!servesHttp) {
      return;
    }

    JdbcSignIn signIn = new JdbcSignIn();
    AuthorizationServer server = new AuthorizationServer(seal.get(), signIn, RESOURCE_PATH);
    server.mount(router);
    router.post(server.authorizePath())
        .handler(BodyHandler.create(false).setBodyLimit(SIGN_IN_FORM_LIMIT_BYTES))
        .blockingHandler(signIn.submit(server), false);

    Handler<RoutingContext> resourceMetadata = ProtectedResource.metadata(RESOURCE_PATH, RESOURCE_PATH);
    router.get(ProtectedResource.metadataPath(RESOURCE_PATH)).handler(resourceMetadata);
    // Where clients look when a challenge does not name the metadata
    router.get(ProtectedResource.WELL_KNOWN_PREFIX).handler(resourceMetadata);
  }
}
