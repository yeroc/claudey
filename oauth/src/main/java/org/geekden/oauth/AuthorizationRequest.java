package org.geekden.oauth;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;
import java.util.Optional;

/**
 * A client's request for authorization, while the user signs in. The sign-in carries it through
 * its page sealed, and may tell the user which client is asking and where they will be sent back.
 */
public final class AuthorizationRequest {

  static final String REDIRECT_URI = "redirect_uri";
  static final String CLIENT_NAME = "client_name";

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
    String redirectUri = redirectUri();
    URI uri;
    try {
      uri = new URI(redirectUri);
    } catch (URISyntaxException e) {
      return redirectUri;
    }
    if (uri.getScheme() == null || uri.getHost() == null) {
      return redirectUri;
    }
    String port = uri.getPort() == -1 ? "" : ":" + uri.getPort();
    return uri.getScheme() + "://" + uri.getHost() + port;
  }

  String redirectUri() {
    return String.valueOf(content.get(REDIRECT_URI));
  }

  Map<String, Object> content() {
    return content;
  }
}
