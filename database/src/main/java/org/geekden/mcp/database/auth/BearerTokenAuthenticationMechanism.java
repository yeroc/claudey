package org.geekden.mcp.database.auth;

import io.quarkus.security.credential.TokenCredential;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.security.identity.request.TokenAuthenticationRequest;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpHeaders;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.Set;

/**
 * Reads the {@code Authorization: Bearer} token of each HTTP request and hands
 * it to {@link CredentialTokenIdentityProvider}.
 * <p>
 * Unauthenticated requests are challenged with a 401 whose
 * {@code WWW-Authenticate} header points MCP clients at the OAuth protected
 * resource metadata (RFC 9728), as the MCP authorization spec requires.
 */
@ApplicationScoped
public class BearerTokenAuthenticationMechanism implements HttpAuthenticationMechanism {

  private static final String BEARER_PREFIX = "Bearer ";

  static final String RESOURCE_METADATA_PATH = "/.well-known/oauth-protected-resource";

  @Override
  public Uni<SecurityIdentity> authenticate(RoutingContext context, IdentityProviderManager identityProviderManager) {
    String authorization = context.request().getHeader(HttpHeaders.AUTHORIZATION);
    if (authorization == null || !authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      // No bearer token: anonymous, which the /mcp permission policy rejects with a challenge
      return Uni.createFrom().nullItem();
    }

    String token = authorization.substring(BEARER_PREFIX.length()).trim();
    return identityProviderManager.authenticate(
        new TokenAuthenticationRequest(new TokenCredential(token, "bearer")));
  }

  @Override
  public Uni<ChallengeData> getChallenge(RoutingContext context) {
    String resourceMetadata = context.request().scheme() + "://" + context.request().authority()
        + RESOURCE_METADATA_PATH;
    return Uni.createFrom().item(new ChallengeData(401, "WWW-Authenticate",
        "Bearer resource_metadata=\"" + resourceMetadata + "\""));
  }

  @Override
  public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
    return Set.of(TokenAuthenticationRequest.class);
  }
}
