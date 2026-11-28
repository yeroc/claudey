package org.geekden.mcp.database.auth;

/**
 * Database connection details carried by an HTTP caller's bearer token.
 *
 * @param url      JDBC URL
 * @param username database username (empty when the database needs none)
 * @param password database password (empty when the database needs none)
 */
public record DatabaseCredentials(String url, String username, String password) {

  /**
   * Hide the password so credentials can be logged or used as a pool key safely.
   */
  @Override
  public String toString() {
    return "DatabaseCredentials[url=" + url + ", username=" + username + "]";
  }
}
