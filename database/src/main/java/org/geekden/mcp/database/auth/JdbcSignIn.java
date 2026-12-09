package org.geekden.mcp.database.auth;

import io.vertx.core.Handler;
import io.vertx.core.http.HttpHeaders;
import io.vertx.ext.web.RoutingContext;
import org.geekden.mcp.database.config.JdbcUrl;
import org.geekden.oauth.AuthorizationRequest;
import org.geekden.oauth.AuthorizationServer;
import org.geekden.oauth.Grant;
import org.geekden.oauth.Seal;
import org.geekden.oauth.SignIn;
import org.jboss.logging.Logger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Signs the user in with the JDBC URL, username and password of the database
 * the MCP client should work with, checked by connecting to it.
 * <p>
 * The details are entered on this server's own page, so the MCP client never
 * sees the password, and are then carried sealed inside the tokens issued.
 * Renewals do not connect again, so a database that is briefly down does not
 * end the client's access; a changed password is noticed when tool calls next
 * open a connection.
 */
final class JdbcSignIn implements SignIn {

  private static final Logger LOG = Logger.getLogger(JdbcSignIn.class);

  private static final long ACCESS_SECONDS = 3600;
  private static final int LOGIN_TIMEOUT_SECONDS = 10;
  private static final String REQUEST = "request";
  private static final String URL = "url";
  private static final String USERNAME = "username";
  private static final String PASSWORD = "password";
  /** sqlite-jdbc's connection property holding the SQLITE_OPEN_* flags to open the file with. */
  private static final String SQLITE_OPEN_MODE = "open_mode";
  /** SQLITE_OPEN_READWRITE without SQLITE_OPEN_CREATE: open an existing file only. */
  private static final String SQLITE_OPEN_EXISTING = "2";

  /** The text of the pages' style element. */
  private static final String STYLE = """
      body { font-family: system-ui, sans-serif; max-width: 30rem; margin: 3rem auto; padding: 0 1rem; line-height: 1.4; }
      label { display: block; margin: 1rem 0; }
      input[type=text], input[type=password] { display: block; width: 100%; box-sizing: border-box; padding: .5rem; margin-top: .25rem; font-size: 1rem; }
      button { padding: .5rem 1.25rem; font-size: 1rem; }
      .hint { color: #666; font-size: .9em; }
      .problem { color: #b00020; }
      """;

  /**
   * Lets the pages load nothing and run no script, applying only their own style element, named
   * by its hash. Leaves out form-action: browsers apply it to the redirect that follows the
   * form's submission, which would stop the user being sent back to the client.
   */
  private static final String CONTENT_SECURITY_POLICY = "default-src 'none'; style-src '"
      + sha256(STYLE) + "'; frame-ancestors 'none'; base-uri 'none'";

  @Override
  public void begin(RoutingContext context, AuthorizationRequest request) {
    page(context, 200, request, new DatabaseCredentials("", "", ""), null);
  }

  @Override
  public Grant refresh(RoutingContext context, Map<String, Object> credential) {
    return grant(DatabaseCredentials.from(credential));
  }

  /**
   * Checks the details posted from the sign-in page by connecting to the
   * database and, if it accepts them, completes the authorization. Blocks
   * while connecting, so it must run on a worker thread.
   */
  Handler<RoutingContext> submit(AuthorizationServer server) {
    return context -> {
      AuthorizationRequest request;
      try {
        request = server.request(form(context, REQUEST));
      } catch (Seal.InvalidSealException e) {
        message(context, 400, "This sign-in has expired. Start again from the app that sent you here.");
        return;
      }

      DatabaseCredentials entered = new DatabaseCredentials(
          form(context, URL).trim(), form(context, USERNAME), form(context, PASSWORD));
      if (entered.url().isEmpty()) {
        page(context, 400, request, entered, "Enter the JDBC URL of the database.");
        return;
      }

      try {
        connect(entered).close();
        LOG.infof("Database sign-in accepted for user '%s'", entered.username());
      } catch (SQLException e) {
        // Drivers' messages may repeat the URL, with any password it carries
        LOG.infof("Database sign-in refused for user '%s': %s", entered.username(),
            JdbcUrl.masked(String.valueOf(e.getMessage())));
        page(context, 400, request, entered, "Could not connect to the database: " + e.getMessage());
        return;
      }
      server.complete(context, request, grant(entered));
    };
  }

  private static Connection connect(DatabaseCredentials credentials) throws SQLException {
    Properties properties = new Properties();
    if (!credentials.username().isEmpty()) {
      properties.setProperty("user", credentials.username());
      properties.setProperty("password", credentials.password());
    }
    // Signing in checks a database; a mistyped SQLite path must not create an empty one
    if (credentials.url().startsWith("jdbc:sqlite:")) {
      properties.setProperty(SQLITE_OPEN_MODE, SQLITE_OPEN_EXISTING);
    }
    // JDBC has no standard per-connection login timeout; PostgreSQL's driver reads this
    // property, in seconds, without changing DriverManager's timeout for the whole JVM
    properties.setProperty("loginTimeout", String.valueOf(LOGIN_TIMEOUT_SECONDS));
    return DriverManager.getConnection(credentials.url(), properties);
  }

  private static Grant grant(DatabaseCredentials credentials) {
    Map<String, Object> credential = credentials.toMap();
    return new Grant(credential, credential, ACCESS_SECONDS);
  }

  private static String form(RoutingContext context, String name) {
    return Objects.requireNonNullElse(context.request().getFormAttribute(name), "");
  }

  /**
   * The sign-in form, naming the client asking, warning where the user will be
   * sent unless it is back to their own device, and keeping what was entered
   * except the password.
   */
  private static void page(RoutingContext context, int status, AuthorizationRequest request,
      DatabaseCredentials entered, String problem) {
    // A redirect to a loopback address returns to the client on the user's own device
    String destinationWarning = request.redirectsToLoopback() ? "" :
        "<p class=\"problem\">After signing in you will be sent to " + escape(request.redirectTarget())
            + ". Only continue if you trust this site.</p>";
    String body = """
        <form method="post">
          <p>%s is requesting access to a database.</p>
          <p>It will be able to do anything the database account you enter here can do.</p>
          %s
          %s
          <input type="hidden" name="request" value="%s">
          <label>JDBC URL
            <input type="text" name="url" value="%s" placeholder="jdbc:postgresql://localhost:5432/mydb" \
        autocomplete="url" required autofocus spellcheck="false">
          </label>
          <label>Username <span class="hint">(blank for SQLite)</span>
            <input type="text" name="username" value="%s" autocomplete="username" spellcheck="false">
          </label>
          <label>Password
            <input type="password" name="password" autocomplete="current-password">
          </label>
          <button type="submit">Connect</button>
        </form>""".formatted(
            escape(request.clientName().orElse("An MCP client")),
            destinationWarning,
            problem == null ? "" : "<p class=\"problem\">" + escape(problem) + "</p>",
            escape(request.sealed()),
            escape(entered.url()),
            escape(entered.username()));
    respond(context, status, body);
  }

  private static void message(RoutingContext context, int status, String text) {
    respond(context, status, "<p class=\"problem\">" + escape(text) + "</p>");
  }

  private static void respond(RoutingContext context, int status, String body) {
    context.response()
        .setStatusCode(status)
        .putHeader(HttpHeaders.CONTENT_TYPE, "text/html; charset=UTF-8")
        .putHeader(HttpHeaders.CACHE_CONTROL, "no-store")
        .putHeader("X-Frame-Options", "DENY")
        .putHeader("Referrer-Policy", "same-origin")
        .putHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY)
        .putHeader("X-Content-Type-Options", "nosniff")
        .end("""
            <!doctype html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Connect to a database</title>
            <style>%s</style>
            </head>
            <body>
            <h1>Connect to a database</h1>
            %s
            </body>
            </html>
            """.formatted(STYLE, body));
  }

  /** The CSP source naming the text by its SHA-256 hash, as {@code sha256-<base64>}. */
  private static String sha256(String text) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      return "sha256-" + Base64.getEncoder().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private static String escape(String text) {
    return text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;");
  }
}
