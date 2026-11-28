package org.geekden.mcp.database.auth;

import java.util.Map;

/**
 * Database connection details granted by a database sign-in and carried,
 * sealed, by the access and refresh tokens issued for it.
 *
 * @param url      JDBC URL
 * @param username database username (empty when the database needs none)
 * @param password database password (empty when the database needs none)
 */
public record DatabaseCredentials(String url, String username, String password) {

  private static final String URL = "url";
  private static final String USERNAME = "username";
  private static final String PASSWORD = "password";

  /**
   * @param credential the credential a token carries, as {@link #toMap()} made it
   */
  static DatabaseCredentials from(Map<String, Object> credential) {
    return new DatabaseCredentials(
        (String) credential.get(URL),
        (String) credential.get(USERNAME),
        (String) credential.get(PASSWORD));
  }

  /**
   * The credential a token carries.
   */
  Map<String, Object> toMap() {
    return Map.of(URL, url, USERNAME, username, PASSWORD, password);
  }

  /**
   * Hide the password so credentials can be logged or used as a pool key safely.
   */
  @Override
  public String toString() {
    return "DatabaseCredentials[url=" + url + ", username=" + username + "]";
  }
}
