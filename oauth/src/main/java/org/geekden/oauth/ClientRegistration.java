package org.geekden.oauth;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * What a client registered, per RFC 7591: where it may be sent back to and, optionally, its name.
 *
 * <p>The client identifier is the registration itself, encoded, so that no record of it need be
 * kept. It is not sealed: anyone may register, so it holds nothing secret, and it remains valid
 * for as long as the client keeps it, whichever key the server seals its tokens with.
 */
record ClientRegistration(List<String> redirectUris, String clientName) {

  static final int CLIENT_NAME_MAX_LENGTH = 100;

  private static final String REDIRECT_URIS = "redirect_uris";
  private static final String CLIENT_NAME = "client_name";

  /**
   * Reads the registration from the client's metadata.
   *
   * @throws InvalidRegistrationException naming the OAuth error if the metadata is unusable
   */
  static ClientRegistration from(JsonObject metadata) {
    List<String> redirectUris = redirectUris(metadata.getValue(REDIRECT_URIS));
    if (redirectUris.isEmpty()) {
      throw new InvalidRegistrationException("invalid_redirect_uri",
          "At least one redirect_uri is required, each given as a string.");
    }
    if (!redirectUris.stream().allMatch(ClientRegistration::isAbsoluteUri)) {
      throw new InvalidRegistrationException("invalid_redirect_uri",
          "Each redirect_uri must be an absolute URI.");
    }

    Object clientName = metadata.getValue(CLIENT_NAME);
    if (clientName != null && !(clientName instanceof String)) {
      throw new InvalidRegistrationException("invalid_client_metadata",
          "client_name must be a string.");
    }
    if (clientName != null && ((String) clientName).length() > CLIENT_NAME_MAX_LENGTH) {
      throw new InvalidRegistrationException("invalid_client_metadata",
          "client_name may be at most " + CLIENT_NAME_MAX_LENGTH + " characters.");
    }
    return new ClientRegistration(redirectUris, (String) clientName);
  }

  /**
   * Recovers the registration a client identifier stands for.
   *
   * @throws InvalidRegistrationException if it is not a usable registration
   */
  static ClientRegistration fromClientId(String clientId) {
    try {
      return from(new JsonObject(new String(Base64.getUrlDecoder().decode(clientId),
          StandardCharsets.UTF_8)));
    } catch (RuntimeException e) {
      throw new InvalidRegistrationException("invalid_client", "Unknown client_id.");
    }
  }

  /** The registration as the base64url JSON, without padding, that identifies the client. */
  String clientId() {
    JsonObject metadata = new JsonObject().put(REDIRECT_URIS, new JsonArray(new ArrayList<>(
        redirectUris)));
    if (clientName != null) {
      metadata.put(CLIENT_NAME, clientName);
    }
    return Base64.getUrlEncoder().withoutPadding()
        .encodeToString(metadata.encode().getBytes(StandardCharsets.UTF_8));
  }

  /** The redirect URIs listed in a registration, or none if they are not a list of strings. */
  private static List<String> redirectUris(Object listed) {
    if (!(listed instanceof JsonArray array)) {
      return List.of();
    }
    List<String> redirectUris = new ArrayList<>();
    for (Object uri : array) {
      if (!(uri instanceof String text)) {
        return List.of();
      }
      redirectUris.add(text);
    }
    return redirectUris;
  }

  /** Whether the text is an absolute URI, which the user can be redirected back to. */
  private static boolean isAbsoluteUri(String text) {
    try {
      return new URI(text).isAbsolute();
    } catch (URISyntaxException e) {
      return false;
    }
  }

  /** A registration, or a client identifier, that cannot be used, and the OAuth error to report. */
  static final class InvalidRegistrationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String error;

    InvalidRegistrationException(String error, String description) {
      super(description);
      this.error = error;
    }

    String error() {
      return error;
    }
  }
}
