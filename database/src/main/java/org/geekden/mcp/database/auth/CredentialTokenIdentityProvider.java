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

import java.util.Optional;

/**
 * Turns a bearer token into a {@link SecurityIdentity} carrying the
 * {@link DatabaseCredentials} the token holds.
 * <p>
 * Tool calls read the credentials back from the identity of the HTTP request
 * that made the call (see {@link #credentialsOf(SecurityIdentity)}).
 */
@ApplicationScoped
public class CredentialTokenIdentityProvider implements IdentityProvider<TokenAuthenticationRequest> {

  private static final String CREDENTIALS_ATTRIBUTE = DatabaseCredentials.class.getName();

  @Override
  public Class<TokenAuthenticationRequest> getRequestType() {
    return TokenAuthenticationRequest.class;
  }

  @Override
  public Uni<SecurityIdentity> authenticate(TokenAuthenticationRequest request, AuthenticationRequestContext context) {
    Optional<DatabaseCredentials> credentials = CredentialToken.decode(request.getToken().getToken());
    if (credentials.isEmpty()) {
      return Uni.createFrom().failure(new AuthenticationFailedException("Invalid bearer token"));
    }

    return Uni.createFrom().item(QuarkusSecurityIdentity.builder()
        .setPrincipal(new QuarkusPrincipal(credentials.get().username()))
        .addAttribute(CREDENTIALS_ATTRIBUTE, credentials.get())
        .build());
  }

  /**
   * @return the database credentials of an identity authenticated by this provider
   */
  public static Optional<DatabaseCredentials> credentialsOf(SecurityIdentity identity) {
    return Optional.ofNullable(identity.getAttribute(CREDENTIALS_ATTRIBUTE));
  }
}
