package org.geekden.oauth;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A client's request for authorization, while the user signs in. The sign-in carries it through
 * its page sealed, and may tell the user which client is asking and where they will be sent back.
 */
public final class AuthorizationRequest {

  static final String REDIRECT_URI = "redirect_uri";
  static final String CLIENT_NAME = "client_name";

  /** Hosts that name the user's own device, as RFC 8252 native app redirects use. */
  private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]");

  private final String sealed;
  private final Map<String, Object> content;

  AuthorizationRequest(String sealed, Map<String, Object> content) {
    this.sealed = sealed;
    this.content = content;
  }

  /** The request, sealed, for the sign-in to carry along and hand back. */
  public String sealed() {
    return sealed;
  }

  /** The name the client registered under, which the client chose and may be anything. */
  public Optional<String> clientName() {
    return Optional.ofNullable((String) content.get(CLIENT_NAME));
  }

  /**
   * Where the user will be sent back to once signed in: the scheme, host and port of the redirect
   * URI, or the whole redirect URI when it names no host.
   */
  public String redirectTarget() {
    return parsedRedirectUri()
        .map(uri -> uri.getScheme() + "://" + uri.getHost()
            + (uri.getPort() == -1 ? "" : ":" + uri.getPort()))
        .orElse(redirectUri());
  }

  /**
   * Whether the user will be sent back over plain HTTP to their own device, where a native app
   * such as a command-line client listens, rather than to some other site.
   */
  public boolean redirectsToLoopback() {
    return parsedRedirectUri()
        .filter(uri -> "http".equalsIgnoreCase(uri.getScheme()))
        .map(uri -> LOOPBACK_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT)))
        .orElse(false);
  }

  /** The redirect URI, when it is a URI that names a scheme and host. */
  private Optional<URI> parsedRedirectUri() {
    try {
      URI uri = new URI(redirectUri());
      return uri.getScheme() == null || uri.getHost() == null ? Optional.empty() : Optional.of(uri);
    } catch (URISyntaxException e) {
      return Optional.empty();
    }
  }

  String redirectUri() {
    return String.valueOf(content.get(REDIRECT_URI));
  }

  Map<String, Object> content() {
    return content;
  }
}
