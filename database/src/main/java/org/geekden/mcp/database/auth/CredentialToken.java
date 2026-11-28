package org.geekden.mcp.database.auth;

import io.vertx.core.json.DecodeException;
import io.vertx.core.json.JsonObject;

import java.util.Base64;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Converts between bearer tokens and the database credentials they carry.
 * <p>
 * PLACEHOLDER ENCODING: a token is base64url-encoded JSON and is NOT
 * encrypted or authenticated, so anyone can mint one. It stands in for
 * AES-GCM sealed tokens and must not be exposed beyond local testing.
 */
public final class CredentialToken {

  private CredentialToken() {
  }

  public static String encode(DatabaseCredentials credentials) {
    String json = new JsonObject()
        .put("url", credentials.url())
        .put("username", credentials.username())
        .put("password", credentials.password())
        .encode();
    return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(UTF_8));
  }

  /**
   * @return the credentials, or empty if the token is malformed
   */
  public static Optional<DatabaseCredentials> decode(String token) {
    JsonObject json;
    try {
      json = new JsonObject(new String(Base64.getUrlDecoder().decode(token), UTF_8));
    } catch (IllegalArgumentException | DecodeException e) {
      // Not base64url, or not a JSON object
      return Optional.empty();
    }

    return stringField(json, "url")
        .filter(url -> !url.isEmpty())
        .map(url -> new DatabaseCredentials(
            url,
            stringField(json, "username").orElse(""),
            stringField(json, "password").orElse("")));
  }

  /**
   * JsonObject#getString converts any value to a string; only accept real strings.
   */
  private static Optional<String> stringField(JsonObject json, String name) {
    return json.getValue(name) instanceof String value ? Optional.of(value) : Optional.empty();
  }
}
