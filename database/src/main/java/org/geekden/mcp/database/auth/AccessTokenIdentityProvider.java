package org.geekden.mcp.database.auth;

import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.identity.AuthenticationRequestContext;
import io.quarkus.security.identity.IdentityProvider;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.TokenAuthenticationRequest;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.geekden.oauth.Seal;

import java.util.Optional;

/**
 * Turns an access token issued by this server's authorization server (see
 * {@link AuthorizationRoutes}) into a {@link SecurityIdentity} carrying the
 * {@link DatabaseCredentials} sealed inside it.
 * <p>
 * Tool calls read the credentials back from the identity of the HTTP request
 * that made the call (see {@link #credentialsOf(SecurityIdentity)}).
 */
@ApplicationScoped
public class AccessTokenIdentityProvider implements IdentityProvider<TokenAuthenticationRequest> {

  private static final String CREDENTIALS_ATTRIBUTE = DatabaseCredentials.class.getName();

  @Inject
  Seal seal;

  @Override
  public Class<TokenAuthenticationRequest> getRequestType() {
    return TokenAuthenticationRequest.class;
  }

  @Override
  public Uni<SecurityIdentity> authenticate(TokenAuthenticationRequest request, AuthenticationRequestContext context) {
    DatabaseCredentials credentials;
    try {
      credentials = DatabaseCredentials.from(seal.unseal(request.getToken().getToken(),
          AuthorizationRoutes.RESOURCE_PATH, Seal.Use.ACCESS_TOKEN));
    } catch (Seal.InvalidSealException e) {
      return Uni.createFrom().failure(new AuthenticationFailedException(e.getMessage()));
    }

    return Uni.createFrom().item(QuarkusSecurityIdentity.builder()
        .setPrincipal(new QuarkusPrincipal(credentials.username()))
        .addAttribute(CREDENTIALS_ATTRIBUTE, credentials)
        .build());
  }

  /**
   * @return the database credentials of an identity authenticated by this provider
   */
  public static Optional<DatabaseCredentials> credentialsOf(SecurityIdentity identity) {
    return Optional.ofNullable(identity.getAttribute(CREDENTIALS_ATTRIBUTE));
  }
}
