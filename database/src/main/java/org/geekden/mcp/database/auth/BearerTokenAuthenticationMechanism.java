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
import org.geekden.oauth.ProtectedResource;

import java.util.Set;

/**
 * Reads the {@code Authorization: Bearer} token of each HTTP request and hands
 * it to {@link AccessTokenIdentityProvider}.
 * <p>
 * Unauthenticated requests are challenged with a 401 whose
 * {@code WWW-Authenticate} header points MCP clients at the OAuth protected
 * resource metadata (RFC 9728), as the MCP authorization spec requires. When
 * a token was sent but refused, the challenge also reports it invalid
 * (RFC 6750), telling the client to refresh it or sign in again.
 */
@ApplicationScoped
public class BearerTokenAuthenticationMechanism implements HttpAuthenticationMechanism {

  private static final String BEARER_PREFIX = "Bearer ";

  @Override
  public Uni<SecurityIdentity> authenticate(RoutingContext context, IdentityProviderManager identityProviderManager) {
    String authorization = context.request().getHeader(HttpHeaders.AUTHORIZATION);
    if (!isBearer(authorization)) {
      // No bearer token: anonymous, which the /mcp permission policy rejects with a challenge
      return Uni.createFrom().nullItem();
    }

    String token = authorization.substring(BEARER_PREFIX.length()).trim();
    return identityProviderManager.authenticate(
        new TokenAuthenticationRequest(new TokenCredential(token, "bearer")));
  }

  @Override
  public Uni<ChallengeData> getChallenge(RoutingContext context) {
    String challenge = ProtectedResource.challenge(context, AuthorizationRoutes.RESOURCE_PATH);
    if (isBearer(context.request().getHeader(HttpHeaders.AUTHORIZATION))) {
      challenge += ", error=\"invalid_token\"";
    }
    return Uni.createFrom().item(new ChallengeData(401, "WWW-Authenticate", challenge));
  }

  private static boolean isBearer(String authorization) {
    return authorization != null
        && authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length());
  }

  @Override
  public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
    return Set.of(TokenAuthenticationRequest.class);
  }
}
