package org.geekden.mcp.database.auth;

import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.ConnectFailureResponse;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.vertx.core.MultiMap;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.geekden.oauth.Seal;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * MCP over Streamable HTTP with sealed access tokens that carry database
 * credentials.
 * <p>
 * Each request is authenticated on its own, so the token sent with a tool call
 * decides which database that call runs against.
 */
@QuarkusTest
@TestProfile(StreamableHttpAuthTest.Profile.class)
class StreamableHttpAuthTest {

  /**
   * Runs as the {@code serve} subcommand would: HTTP listener on and no
   * database configured through the environment.
   */
  public static class Profile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      return Map.of(
          "quarkus.http.host-enabled", "true",
          "db.jdbc.url", ""
      );
    }
  }

  @ConfigProperty(name = "quarkus.http.host")
  String httpHost;

  @Inject
  Seal seal;

  private static final String ALPHA_URL = "jdbc:sqlite:target/StreamableHttpAuthTest-alpha.db";
  private static final String BETA_URL = "jdbc:sqlite:target/StreamableHttpAuthTest-beta.db";

  @BeforeAll
  static void createDatabases() throws Exception {
    // DriverManager discovers drivers once per JVM, in whichever Quarkus test
    // classloader came first; register this application's copy of the driver
    Class.forName("org.sqlite.JDBC");
    createOwnerDatabase("target/StreamableHttpAuthTest-alpha.db", "alpha");
    createOwnerDatabase("target/StreamableHttpAuthTest-beta.db", "beta");
  }

  private static void createOwnerDatabase(String file, String owner) throws Exception {
    Files.deleteIfExists(Path.of(file));
    try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file);
         Statement stmt = conn.createStatement()) {
      stmt.execute("CREATE TABLE owner (name TEXT)");
      stmt.execute("INSERT INTO owner VALUES ('" + owner + "')");
    }
  }

  private String tokenFor(String url) {
    return seal.seal("/mcp", Seal.Use.ACCESS_TOKEN, credentialsFor(url), 3600);
  }

  /** The credential a database sign-in grants: what access tokens carry. */
  private static Map<String, Object> credentialsFor(String url) {
    return Map.of("url", url, "username", "", "password", "");
  }

  @Test
  void testMissingTokenIsChallenged() {
    AtomicReference<ConnectFailureResponse> failure = new AtomicReference<>();
    McpStreamableTestClient client = McpAssured.newStreamableClient()
        .setExpectConnectFailure(failure::set)
        .build()
        .connect();

    assertThat("Client should not connect without a token",
        client.isConnected(), is(false));
    assertThat("Missing token should be rejected with HTTP 401",
        failure.get().statusCode(), is(401));
    assertThat("Challenge should point clients at the protected resource metadata",
        wwwAuthenticate(failure.get()),
        contains(allOf(
            startsWith("Bearer "),
            containsString("resource_metadata=\""),
            endsWith("/.well-known/oauth-protected-resource/mcp\""))));
  }

  @Test
  void testInvalidTokenIsChallenged() {
    AtomicReference<ConnectFailureResponse> failure = new AtomicReference<>();
    McpStreamableTestClient client = McpAssured.newStreamableClient()
        .setBearerToken("nonsense")
        .setExpectConnectFailure(failure::set)
        .build()
        .connect();

    assertThat("Client should not connect with an invalid token",
        client.isConnected(), is(false));
    assertThat("Invalid token should be rejected with HTTP 401",
        failure.get().statusCode(), is(401));
    assertThat("Invalid token should be challenged and reported invalid",
        wwwAuthenticate(failure.get()),
        contains(allOf(
            containsString("resource_metadata=\""),
            endsWith(", error=\"invalid_token\""))));
  }

  @Test
  void testTokenSealedForAnotherUseIsChallenged() {
    // A refresh token carries the same credentials, but must not be accepted as an access token
    AtomicReference<ConnectFailureResponse> failure = new AtomicReference<>();
    McpStreamableTestClient client = McpAssured.newStreamableClient()
        .setBearerToken(seal.seal("/mcp", Seal.Use.REFRESH_TOKEN, credentialsFor(ALPHA_URL), 3600))
        .setExpectConnectFailure(failure::set)
        .build()
        .connect();

    assertThat("Client should not connect with a refresh token",
        client.isConnected(), is(false));
    assertThat("Refresh token should be rejected with HTTP 401",
        failure.get().statusCode(), is(401));
  }

  @Test
  void testListenerIsBoundToLoopbackOnly() {
    assertThat("HTTP listener should only accept local connections",
        httpHost, is("127.0.0.1"));
  }

  @Test
  void testForeignOriginIsRejected() {
    // DNS rebinding: a web page on another origin reaching the local server
    AtomicReference<ConnectFailureResponse> failure = new AtomicReference<>();
    McpStreamableTestClient client = McpAssured.newStreamableClient()
        .setBearerToken(tokenFor(ALPHA_URL))
        .setAdditionalHeaders(message -> MultiMap.caseInsensitiveMultiMap()
            .add("Origin", "http://rebound.example"))
        .setExpectConnectFailure(failure::set)
        .build()
        .connect();

    assertThat("Client from a foreign origin should not connect",
        client.isConnected(), is(false));
    assertThat("Foreign origin should be rejected with HTTP 403",
        failure.get().statusCode(), is(403));
  }

  @Test
  void testEachRequestUsesTheDatabaseFromItsOwnToken() {
    // One MCP session; the bearer token is switched between tool calls
    AtomicReference<String> currentToken = new AtomicReference<>(tokenFor(ALPHA_URL));
    McpStreamableTestClient client = McpAssured.newStreamableClient()
        .setAdditionalHeaders(message -> MultiMap.caseInsensitiveMultiMap()
            .add("Authorization", "Bearer " + currentToken.get()))
        .build()
        .connect();

    try {
      assertThat("Client should connect with a valid token",
          client.isConnected(), is(true));

      assertOwnerQueryReturns(client, "alpha", "beta");

      currentToken.set(tokenFor(BETA_URL));
      assertOwnerQueryReturns(client, "beta", "alpha");

      currentToken.set(tokenFor(ALPHA_URL));
      assertOwnerQueryReturns(client, "alpha", "beta");
    } finally {
      client.disconnect();
    }
  }

  private static void assertOwnerQueryReturns(McpStreamableTestClient client, String expected, String other) {
    client.when()
        .toolsCall("executeSql", Map.of("query", "SELECT name FROM owner"), (ToolResponse response) -> {
          String text = response.firstContent().asText().text();
          assertThat("Tool call should succeed: " + text, response.isError(), is(false));
          assertThat("Query should run against the token's database",
              text, allOf(containsString(expected), not(containsString(other))));
        })
        .thenAssertResults();
  }

  private static List<String> wwwAuthenticate(ConnectFailureResponse response) {
    return response.headers().entrySet().stream()
        .filter(header -> header.getKey().equalsIgnoreCase("WWW-Authenticate"))
        .flatMap(header -> header.getValue().stream())
        .toList();
  }
}
