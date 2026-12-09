package org.geekden.mcp.database.auth;

import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * The OAuth flow an MCP client such as Claude Code follows against the
 * {@code serve} endpoint, over real HTTP: discovery from the 401 challenge,
 * client registration, sign-in on the database form, code exchange, and tool
 * calls with the access token issued.
 */
@QuarkusTest
@TestProfile(OAuthSignInTest.Profile.class)
class OAuthSignInTest {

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

  private static final String DATABASE_FILE = "target/OAuthSignInTest.db";
  private static final String DATABASE_URL = "jdbc:sqlite:" + DATABASE_FILE;
  private static final String REDIRECT_URI = "http://127.0.0.1:33418/callback";
  private static final String CLIENT_STATE = "client-state";
  /** The example of RFC 7636, Appendix B. */
  private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
  private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
  private static final Pattern SEALED_REQUEST =
      Pattern.compile("name=\"request\" value=\"([^\"]+)\"");
  private static final Pattern STYLE_ELEMENT =
      Pattern.compile("<style>(.*?)</style>", Pattern.DOTALL);
  private static final Pattern CONTENT_SECURITY_POLICY = Pattern.compile(
      "default-src 'none'; style-src 'sha256-([A-Za-z0-9+/=]+)'; frame-ancestors 'none'; base-uri 'none'");
  private static final Pattern RESOURCE_METADATA =
      Pattern.compile("resource_metadata=\"([^\"]+)\"");

  private static final HttpClient HTTP = HttpClient.newBuilder()
      .followRedirects(HttpClient.Redirect.NEVER)
      .build();

  @TestHTTPResource("/")
  URI base;

  @BeforeAll
  static void createDatabase() throws Exception {
    // DriverManager discovers drivers once per JVM, in whichever Quarkus test
    // classloader came first; register this application's copy of the driver
    Class.forName("org.sqlite.JDBC");
    Files.deleteIfExists(Path.of(DATABASE_FILE));
    try (Connection conn = DriverManager.getConnection(DATABASE_URL);
         Statement stmt = conn.createStatement()) {
      stmt.execute("CREATE TABLE owner (name TEXT)");
      stmt.execute("INSERT INTO owner VALUES ('alpha')");
    }
  }

  @AfterAll
  static void closeClient() {
    HTTP.close();
  }

  @Test
  void testClientDiscoversSignsInAndCallsTools() throws Exception {
    // An MCP request without a token is challenged with the resource metadata
    HttpResponse<String> challenged = post(base.resolve("mcp"), "application/json",
        initializeRequest().encode());
    assertThat("Request without a token should be refused", challenged.statusCode(), is(401));
    String challenge = challenged.headers().firstValue("WWW-Authenticate").orElse("");
    Matcher resourceMetadata = RESOURCE_METADATA.matcher(challenge);
    assertThat("Challenge should name the resource metadata: " + challenge,
        resourceMetadata.find(), is(true));
    assertThat("Challenge should not report a token error when none was sent",
        challenge, not(containsString("error=")));

    // The resource metadata names the authorization server
    URI resourceMetadataUri = URI.create(resourceMetadata.group(1));
    assertThat("Resource metadata should be served on this server, suffixed by the resource path",
        resourceMetadataUri, is(base.resolve(".well-known/oauth-protected-resource/mcp")));
    JsonObject resource = getJson(resourceMetadataUri);
    assertThat("Should describe the MCP endpoint",
        resource.getString("resource"), is(base.resolve("mcp").toString()));
    String issuer = resource.getJsonArray("authorization_servers").getString(0);
    assertThat("Should name this server's authorization server",
        issuer, is(base.resolve("mcp").toString()));

    // RFC 8414: the issuer's metadata lives at the well-known path suffixed by the issuer's path
    URI issuerUri = URI.create(issuer);
    JsonObject server = getJson(issuerUri.resolve(
        "/.well-known/oauth-authorization-server" + issuerUri.getPath()));
    assertThat("Authorization server should name itself as issuer",
        server.getString("issuer"), is(issuer));

    // Register, sign in on the form, and exchange the code
    JsonObject tokens = signIn(server);
    assertThat("Should issue a bearer token", tokens.getString("token_type"), is("Bearer"));
    assertThat("Access token should last an hour", tokens.getLong("expires_in"), is(3600L));
    assertThat("Should issue a refresh token", tokens.getString("refresh_token"), not(emptyOrNullString()));

    assertOwnerQueryReturnsAlpha(tokens.getString("access_token"));
  }

  @Test
  void testRefreshTokenIssuesWorkingAccessToken() throws Exception {
    JsonObject server = authorizationServerMetadata();
    JsonObject tokens = signIn(server);

    HttpResponse<String> refreshed = postForm(URI.create(server.getString("token_endpoint")), Map.of(
        "grant_type", "refresh_token",
        "refresh_token", tokens.getString("refresh_token")));

    assertThat("Refresh should succeed: " + refreshed.body(), refreshed.statusCode(), is(200));
    String accessToken = new JsonObject(refreshed.body()).getString("access_token");
    assertThat("Should issue a fresh access token",
        accessToken, allOf(not(emptyOrNullString()), not(tokens.getString("access_token"))));
    assertOwnerQueryReturnsAlpha(accessToken);
  }

  @Test
  void testDatabaseThatCannotBeOpenedShowsFormAgainWithError() throws Exception {
    JsonObject server = authorizationServerMetadata();
    String request = sealedRequest(server, register(server));
    String unreachableUrl = "jdbc:sqlite:target/no-such-directory/<owner>.db";

    HttpResponse<String> refused = postForm(URI.create(server.getString("authorization_endpoint")), Map.of(
        "request", request,
        "url", unreachableUrl,
        "username", "someone",
        "password", "secret-password"));

    assertThat("Should refuse the sign-in", refused.statusCode(), is(400));
    assertThat("Should not redirect to the client",
        refused.headers().firstValue("Location").isPresent(), is(false));
    assertThat("Should show the form again, carrying the request along",
        refused.body(), containsString("name=\"request\" value=\"" + request + "\""));
    assertThat("Should still name the requesting client",
        refused.body(), containsString("OAuthSignInTest is requesting access to a database."));
    assertThat("Should explain that the database could not be opened",
        refused.body(), containsString("Could not connect to the database"));
    assertThat("Should keep the JDBC URL entered, escaped",
        refused.body(), containsString("value=\"jdbc:sqlite:target/no-such-directory/&lt;owner&gt;.db\""));
    assertThat("Should keep the username entered",
        refused.body(), containsString("value=\"someone\""));
    assertThat("Should never send the password back",
        refused.body(), not(containsString("secret-password")));
  }

  @Test
  void testSignInToAMissingSqliteFileIsRefusedWithoutCreatingIt() throws Exception {
    JsonObject server = authorizationServerMetadata();
    String request = sealedRequest(server, register(server));
    Path missing = Path.of("target/OAuthSignInTest-missing.db");
    Files.deleteIfExists(missing);

    HttpResponse<String> refused = postForm(URI.create(server.getString("authorization_endpoint")), Map.of(
        "request", request,
        "url", "jdbc:sqlite:" + missing));

    assertThat("Should refuse the sign-in", refused.statusCode(), is(400));
    assertThat("Should explain that the database file could not be opened",
        refused.body(), containsString("Could not connect to the database: [SQLITE_CANTOPEN]"));
    assertThat("Should not create the database file", Files.exists(missing), is(false));
  }

  @Test
  void testRefusedSignInLogsNoPasswordFromTheUrl() throws Exception {
    JsonObject server = authorizationServerMetadata();
    String request = sealedRequest(server, register(server));
    List<String> logged = new CopyOnWriteArrayList<>();
    Logger logger = Logger.getLogger(JdbcSignIn.class.getName());
    Handler capture = new Handler() {
      @Override
      public void publish(LogRecord record) {
        logged.add(record.getMessage() + " " + Arrays.toString(record.getParameters()));
      }

      @Override
      public void flush() {
      }

      @Override
      public void close() {
      }
    };
    logger.addHandler(capture);
    logger.setUseParentHandlers(false);
    HttpResponse<String> refused;
    try {
      // No driver accepts this URL, and DriverManager's error message repeats it
      refused = postForm(URI.create(server.getString("authorization_endpoint")), Map.of(
          "request", request,
          "url", "jdbc:postgres://bob:pwSECRET@localhost/db"));
    } finally {
      logger.removeHandler(capture);
      logger.setUseParentHandlers(true);
    }

    assertThat("Should refuse the sign-in", refused.statusCode(), is(400));
    assertThat("Should log the refusal with the URL, its password masked", logged,
        hasItem(allOf(containsString("refused"), containsString("jdbc:postgres://bob:***@localhost/db"))));
    assertThat("Should not log the password", logged, everyItem(not(containsString("pwSECRET"))));
  }

  @Test
  void testSignInWithoutJdbcUrlShowsFormAgainWithError() throws Exception {
    JsonObject server = authorizationServerMetadata();
    String request = sealedRequest(server, register(server));

    HttpResponse<String> refused = postForm(URI.create(server.getString("authorization_endpoint")), Map.of(
        "request", request,
        "url", " "));

    assertThat("Should refuse the sign-in", refused.statusCode(), is(400));
    assertThat("Should ask for the JDBC URL",
        refused.body(), containsString("Enter the JDBC URL of the database."));
    assertThat("Should show the form again, carrying the request along",
        refused.body(), containsString("name=\"request\" value=\"" + request + "\""));
  }

  @Test
  void testSignInFormForALoopbackRedirectNamesTheClientOnly() throws Exception {
    JsonObject server = authorizationServerMetadata();

    String form = signInForm(server, register(server));

    assertThat("Should name the client", form, containsString(
        "<p>OAuthSignInTest is requesting access to a database.</p>"));
    assertThat("Should not name the host of a redirect back to this device",
        form, allOf(not(containsString("127.0.0.1")), not(containsString("sent to"))));
  }

  @Test
  void testSignInFormWarnsWhereANonLoopbackRedirectSendsTheUser() throws Exception {
    JsonObject server = authorizationServerMetadata();
    String redirectUri = "https://client.example/callback";

    String form = signInForm(server, register(server, "OAuthSignInTest", redirectUri), redirectUri);

    assertThat("Should warn where the user will be sent", form, containsString(
        "After signing in you will be sent to https://client.example. "
            + "Only continue if you trust this site."));
  }

  @Test
  void testSignInFormEscapesTheRedirectTarget() throws Exception {
    JsonObject server = authorizationServerMetadata();
    // Without a host the whole redirect URI is shown, and a URI may hold & and '
    String redirectUri = "com.example.app:/callback?a=1&b='x'";

    String form = signInForm(server, register(server, "OAuthSignInTest", redirectUri), redirectUri);

    assertThat("Should show the redirect target as text", form, containsString(
        "sent to com.example.app:/callback?a=1&amp;b=&#39;x&#39;."));
    assertThat("Should not put the redirect target into the page unescaped",
        form, not(containsString("b='x'")));
  }

  @Test
  void testSignInFormCallsAnUnnamedClientAnMcpClient() throws Exception {
    JsonObject server = authorizationServerMetadata();

    String form = signInForm(server, register(server, null));

    assertThat("Should describe the client generically", form,
        containsString("An MCP client is requesting access to a database."));
  }

  @Test
  void testSignInFormEscapesTheClientName() throws Exception {
    JsonObject server = authorizationServerMetadata();

    String form = signInForm(server, register(server, "<b onclick=\"steal()\">Bank</b>"));

    assertThat("Should show the client name as text", form, containsString(
        "&lt;b onclick=&quot;steal()&quot;&gt;Bank&lt;/b&gt; is requesting access to a database."));
    assertThat("Should not render the client name as markup", form, not(containsString("<b ")));
  }

  @Test
  void testSignInFormIsOneBrowsersCanFillAndSave() throws Exception {
    JsonObject server = authorizationServerMetadata();

    String form = signInForm(server, register(server));

    assertThat("Should post the form to the page it came from",
        form, containsString("<form method=\"post\">"));
    assertThat("Should submit with a button", form, containsString("<button type=\"submit\">"));
    assertThat("JDBC URL should be free text filled as a URL", inputNamed(form, "url"),
        allOf(containsString("type=\"text\""), containsString("autocomplete=\"url\"")));
    assertThat("Username should be filled as a username", inputNamed(form, "username"),
        allOf(containsString("type=\"text\""), containsString("autocomplete=\"username\"")));
    assertThat("Password should be filled as the current password", inputNamed(form, "password"),
        allOf(containsString("type=\"password\""),
            containsString("autocomplete=\"current-password\"")));
  }

  @Test
  void testSignInPagesAllowOnlyTheirOwnStyles() throws Exception {
    JsonObject server = authorizationServerMetadata();
    HttpResponse<String> form = signInPage(server, register(server), REDIRECT_URI);
    HttpResponse<String> expired = postForm(URI.create(server.getString("authorization_endpoint")),
        Map.of("request", "forged"));

    for (HttpResponse<String> page : List.of(form, expired)) {
      String policy = page.headers().firstValue("Content-Security-Policy").orElse("");
      Matcher allowedStyle = CONTENT_SECURITY_POLICY.matcher(policy);
      assertThat("Should allow nothing but the page's own style element: " + policy,
          allowedStyle.matches(), is(true));
      Matcher style = STYLE_ELEMENT.matcher(page.body());
      assertThat("Page should have a style element", style.find(), is(true));
      String styleHash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
          .digest(style.group(1).getBytes(StandardCharsets.UTF_8)));
      assertThat("Should allow the style element by the hash of its text",
          allowedStyle.group(1), is(styleHash));
      assertThat("Should not let the browser guess the content type",
          page.headers().firstValue("X-Content-Type-Options").orElse(""), is("nosniff"));
    }
  }

  @Test
  void testSignInFormSubmitsWithItsOrigin() throws Exception {
    JsonObject server = authorizationServerMetadata();
    HttpResponse<String> form = signInPage(server, register(server), REDIRECT_URI);

    // Under no-referrer, browsers send "Origin: null" with the form, which CORS refuses
    assertThat("Should let the browser send the page's origin with the form, and no referrer elsewhere",
        form.headers().firstValue("Referrer-Policy").orElse(""), is("same-origin"));
  }

  @Test
  void testSignInWithForgedRequestIsRefused() throws Exception {
    JsonObject server = authorizationServerMetadata();

    HttpResponse<String> refused = postForm(URI.create(server.getString("authorization_endpoint")), Map.of(
        "request", "forged",
        "url", DATABASE_URL));

    assertThat("Should refuse the sign-in", refused.statusCode(), is(400));
    assertThat("Should not redirect anywhere",
        refused.headers().firstValue("Location").isPresent(), is(false));
    assertThat("Should send the user back to the app",
        refused.body(), containsString("This sign-in has expired. Start again from the app that sent you here."));
  }

  @Test
  void testTamperedAccessTokenIsChallenged() throws Exception {
    String accessToken = signIn(authorizationServerMetadata()).getString("access_token");
    int middle = accessToken.length() / 2;
    char replacement = accessToken.charAt(middle) == 'A' ? 'B' : 'A';
    String tampered = accessToken.substring(0, middle) + replacement + accessToken.substring(middle + 1);

    HttpResponse<String> refused = HTTP.send(HttpRequest.newBuilder(base.resolve("mcp"))
        .header("Content-Type", "application/json")
        .header("Accept", "application/json, text/event-stream")
        .header("Authorization", "Bearer " + tampered)
        .POST(HttpRequest.BodyPublishers.ofString(initializeRequest().encode()))
        .build(), HttpResponse.BodyHandlers.ofString());

    assertThat("Tampered token should be refused", refused.statusCode(), is(401));
    assertThat("Challenge should report the token invalid and name the resource metadata",
        refused.headers().firstValue("WWW-Authenticate").orElse(""),
        is("Bearer resource_metadata=\"" + base.resolve(".well-known/oauth-protected-resource/mcp")
            + "\", error=\"invalid_token\""));
  }

  @Test
  void testStaleAccessTokenDoesNotBlockDiscoveryRegistrationSignInOrRefresh() throws Exception {
    // Clients may send the access token they stored, which a restarted server no longer accepts,
    // with every request, including those that get them a new one
    JsonObject server = authorizationServerMetadata();
    String refreshToken = signIn(server).getString("refresh_token");

    assertThat("Resource metadata should be served despite a stale token",
        sendWithStaleToken(HttpRequest.newBuilder(base.resolve(".well-known/oauth-protected-resource/mcp"))
            .GET()).statusCode(), is(200));
    assertThat("Authorization server metadata should be served despite a stale token",
        sendWithStaleToken(HttpRequest.newBuilder(base.resolve(".well-known/oauth-authorization-server/mcp"))
            .GET()).statusCode(), is(200));

    HttpResponse<String> registered = sendWithStaleToken(
        HttpRequest.newBuilder(URI.create(server.getString("registration_endpoint")))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(
                new JsonObject().put("redirect_uris", JsonArray.of(REDIRECT_URI)).encode())));
    assertThat("Registration should succeed despite a stale token: " + registered.body(),
        registered.statusCode(), is(201));

    URI authorize = URI.create(server.getString("authorization_endpoint") + "?" + formEncode(Map.of(
        "response_type", "code",
        "client_id", new JsonObject(registered.body()).getString("client_id"),
        "redirect_uri", REDIRECT_URI,
        "code_challenge", CHALLENGE,
        "code_challenge_method", "S256")));
    assertThat("Sign-in form should be shown despite a stale token",
        sendWithStaleToken(HttpRequest.newBuilder(authorize).GET()).statusCode(), is(200));

    HttpResponse<String> refreshed = sendWithStaleToken(
        HttpRequest.newBuilder(URI.create(server.getString("token_endpoint")))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(formEncode(Map.of(
                "grant_type", "refresh_token",
                "refresh_token", refreshToken)))));
    assertThat("Refresh should succeed despite a stale token: " + refreshed.body(),
        refreshed.statusCode(), is(200));
  }

  @Test
  void testRequestsAddressedToAnotherHostAreRefused() throws Exception {
    // DNS rebinding: a web page whose host name resolves to this server's address
    JsonObject server = authorizationServerMetadata();
    String registration = new JsonObject().put("redirect_uris", JsonArray.of(REDIRECT_URI)).encode();
    String authorize = URI.create(server.getString("authorization_endpoint")).getPath() + "?"
        + formEncode(Map.of(
            "response_type", "code",
            "client_id", register(server),
            "redirect_uri", REDIRECT_URI,
            "code_challenge", CHALLENGE,
            "code_challenge_method", "S256"));
    String localHost = base.getHost() + ":" + base.getPort();

    assertThat("Registration addressed to this server should succeed",
        statusOfRawRequest("POST", "/mcp/register", localHost, registration), is(201));
    assertThat("Registration addressed to another host should be refused",
        statusOfRawRequest("POST", "/mcp/register", "rebound.example", registration), is(400));
    assertThat("Sign-in addressed to this server should be shown",
        statusOfRawRequest("GET", authorize, localHost, null), is(200));
    assertThat("Sign-in addressed to another host should be refused",
        statusOfRawRequest("GET", authorize, "rebound.example", null), is(400));
  }

  @Test
  void testResourceMetadataIsAlsoServedAtTheRootWellKnownPath() throws Exception {
    // Clients that do not read resource_metadata from the challenge look here
    JsonObject root = getJson(base.resolve(".well-known/oauth-protected-resource"));

    assertThat("Should describe the MCP endpoint",
        root.getString("resource"), is(base.resolve("mcp").toString()));
    assertThat("Should name this server's authorization server",
        root.getJsonArray("authorization_servers"), is(JsonArray.of(base.resolve("mcp").toString())));
  }

  private void assertOwnerQueryReturnsAlpha(String accessToken) {
    McpStreamableTestClient client = McpAssured.newStreamableClient()
        .setBearerToken(accessToken)
        .build()
        .connect();
    try {
      assertThat("Client should connect with the access token", client.isConnected(), is(true));
      client.when()
          .toolsCall("executeSql", Map.of("query", "SELECT name FROM owner"), (ToolResponse response) -> {
            String text = response.firstContent().asText().text();
            assertThat("Tool call should succeed: " + text, response.isError(), is(false));
            assertThat("Query should run against the database signed in to", text, containsString("alpha"));
          })
          .thenAssertResults();
    } finally {
      client.disconnect();
    }
  }

  private JsonObject authorizationServerMetadata() throws Exception {
    return getJson(base.resolve(".well-known/oauth-authorization-server/mcp"));
  }

  /**
   * Registers a client and signs in to the test database as a user would on
   * the form, returning the token response.
   */
  private JsonObject signIn(JsonObject server) throws Exception {
    String clientId = register(server);
    String request = sealedRequest(server, clientId);

    HttpResponse<String> signedIn = postForm(URI.create(server.getString("authorization_endpoint")), Map.of(
        "request", request,
        "url", DATABASE_URL,
        "username", "",
        "password", ""));
    assertThat("Sign-in should redirect to the client: " + signedIn.body(), signedIn.statusCode(), is(302));
    String location = signedIn.headers().firstValue("Location").orElse("");
    assertThat("Should return to the client's redirect URI", location, startsWith(REDIRECT_URI + "?"));
    Map<String, String> callback = queryParameters(URI.create(location));
    assertThat("Should return the client's state", callback, hasEntry("state", CLIENT_STATE));

    HttpResponse<String> exchanged = postForm(URI.create(server.getString("token_endpoint")), Map.of(
        "grant_type", "authorization_code",
        "code", callback.get("code"),
        "code_verifier", VERIFIER,
        "redirect_uri", REDIRECT_URI,
        "client_id", clientId));
    assertThat("Code exchange should succeed: " + exchanged.body(), exchanged.statusCode(), is(200));
    return new JsonObject(exchanged.body());
  }

  private String register(JsonObject server) throws Exception {
    return register(server, "OAuthSignInTest");
  }

  /** Registers a client under the name, or unnamed when it is null. */
  private String register(JsonObject server, String clientName) throws Exception {
    return register(server, clientName, REDIRECT_URI);
  }

  /** Registers a client for the redirect URI under the name, or unnamed when it is null. */
  private String register(JsonObject server, String clientName, String redirectUri) throws Exception {
    JsonObject metadata = new JsonObject().put("redirect_uris", JsonArray.of(redirectUri));
    if (clientName != null) {
      metadata.put("client_name", clientName);
    }
    HttpResponse<String> registered = post(URI.create(server.getString("registration_endpoint")),
        "application/json", metadata.encode());
    assertThat("Registration should succeed: " + registered.body(), registered.statusCode(), is(201));
    return new JsonObject(registered.body()).getString("client_id");
  }

  /** Opens the authorization endpoint and reads the sealed request off the sign-in form. */
  private String sealedRequest(JsonObject server, String clientId) throws Exception {
    Matcher request = SEALED_REQUEST.matcher(signInForm(server, clientId));
    assertThat("Form should carry the sealed request", request.find(), is(true));
    return request.group(1);
  }

  /** Opens the authorization endpoint, returning the sign-in form shown. */
  private String signInForm(JsonObject server, String clientId) throws Exception {
    return signInForm(server, clientId, REDIRECT_URI);
  }

  /** Opens the authorization endpoint for the redirect URI, returning the sign-in form shown. */
  private String signInForm(JsonObject server, String clientId, String redirectUri) throws Exception {
    HttpResponse<String> form = signInPage(server, clientId, redirectUri);
    assertThat("Should show the sign-in form: " + form.body(), form.statusCode(), is(200));
    assertThat("Should be an HTML page",
        form.headers().firstValue("Content-Type").orElse(""), startsWith("text/html"));
    assertThat("Should ask for the JDBC URL, username and password", form.body(), allOf(
        containsString("name=\"url\""), containsString("name=\"username\""), containsString("name=\"password\"")));
    return form.body();
  }

  /** Opens the authorization endpoint for the redirect URI, returning the response. */
  private HttpResponse<String> signInPage(JsonObject server, String clientId, String redirectUri)
      throws Exception {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("response_type", "code");
    query.put("client_id", clientId);
    query.put("redirect_uri", redirectUri);
    query.put("code_challenge", CHALLENGE);
    query.put("code_challenge_method", "S256");
    query.put("state", CLIENT_STATE);
    URI authorize = URI.create(server.getString("authorization_endpoint") + "?" + formEncode(query));

    return HTTP.send(HttpRequest.newBuilder(authorize).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }

  /** The input element named so on the page. */
  private static String inputNamed(String page, String name) {
    Matcher input = Pattern.compile("<input[^>]*name=\"" + name + "\"[^>]*>").matcher(page);
    assertThat("Page should have an input named " + name, input.find(), is(true));
    return input.group();
  }

  private static JsonObject initializeRequest() {
    return new JsonObject()
        .put("jsonrpc", "2.0")
        .put("id", 1)
        .put("method", "initialize")
        .put("params", new JsonObject()
            .put("protocolVersion", "2025-06-18")
            .put("capabilities", new JsonObject())
            .put("clientInfo", new JsonObject().put("name", "OAuthSignInTest").put("version", "1")));
  }

  /**
   * Sends a request naming the given Host, which java.net.http will not set,
   * and returns the response's status code.
   */
  private int statusOfRawRequest(String method, String pathAndQuery, String host, String json)
      throws Exception {
    byte[] body = json == null ? new byte[0] : json.getBytes(StandardCharsets.UTF_8);
    String head = method + " " + pathAndQuery + " HTTP/1.1\r\n"
        + "Host: " + host + "\r\n"
        + (json == null ? "" : "Content-Type: application/json\r\n")
        + "Content-Length: " + body.length + "\r\n"
        + "Connection: close\r\n\r\n";
    try (Socket socket = new Socket(base.getHost(), base.getPort())) {
      OutputStream out = socket.getOutputStream();
      out.write(head.getBytes(StandardCharsets.US_ASCII));
      out.write(body);
      out.flush();
      String statusLine = new BufferedReader(new InputStreamReader(socket.getInputStream(),
          StandardCharsets.US_ASCII)).readLine();
      return Integer.parseInt(statusLine.split(" ")[1]);
    }
  }

  /** Sends the request with an access token this server did not issue, as after a restart. */
  private static HttpResponse<String> sendWithStaleToken(HttpRequest.Builder request) throws Exception {
    return HTTP.send(request.header("Authorization", "Bearer stale-access-token").build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private static JsonObject getJson(URI uri) throws Exception {
    HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(uri).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat("GET " + uri + " should succeed: " + response.body(), response.statusCode(), is(200));
    return new JsonObject(response.body());
  }

  private static HttpResponse<String> post(URI uri, String contentType, String body) throws Exception {
    return HTTP.send(HttpRequest.newBuilder(uri)
        .header("Content-Type", contentType)
        .header("Accept", "application/json, text/event-stream")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build(), HttpResponse.BodyHandlers.ofString());
  }

  private static HttpResponse<String> postForm(URI uri, Map<String, String> form) throws Exception {
    return post(uri, "application/x-www-form-urlencoded", formEncode(form));
  }

  private static String formEncode(Map<String, String> fields) {
    return fields.entrySet().stream()
        .map(field -> URLEncoder.encode(field.getKey(), StandardCharsets.UTF_8) + "="
            + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
  }

  private static Map<String, String> queryParameters(URI uri) {
    Map<String, String> parameters = new LinkedHashMap<>();
    for (String pair : uri.getRawQuery().split("&")) {
      String[] parts = pair.split("=", 2);
      parameters.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
          URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
    }
    return parameters;
  }
}
