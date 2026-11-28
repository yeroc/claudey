package org.geekden.oauth;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.startsWith;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.handler.BodyHandler;

class AuthorizationServerTest {

  private static final String RESOURCE = "/mcp";
  private static final String REDIRECT_URI = "http://127.0.0.1:33418/callback";
  private static final String CLIENT_STATE = "client-state";
  /** The example of RFC 7636, Appendix B. */
  private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
  private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
  private static final Pattern SEALED_REQUEST =
      Pattern.compile("name=\"request\" value=\"([^\"]+)\"");

  private final Seal seal = new Seal(new byte[32]);
  private final FormSignIn signIn = new FormSignIn();
  private final AuthorizationServer authorization = new AuthorizationServer(seal, signIn, RESOURCE);
  private final LocalServer server = new LocalServer();
  private final LogCapture log = new LogCapture();

  @BeforeEach
  void start() {
    authorization.mount(server.router);
    server.router.post(authorization.authorizePath())
        .handler(BodyHandler.create(false))
        .handler(signIn.submit(authorization));
    server.start();
  }

  @AfterEach
  void stop() {
    server.close();
    log.close();
  }

  @Test
  void servesMetadataNamingItsEndpoints() throws Exception {
    HttpResponse<String> response = server.get("/.well-known/oauth-authorization-server/mcp");

    assertThat("Should succeed", response.statusCode(), is(200));
    JsonObject metadata = new JsonObject(response.body());
    String base = server.base();
    assertThat("Should name the issuer", metadata.getString("issuer"), is(base + "/mcp"));
    assertThat("Should name the authorization endpoint",
        metadata.getString("authorization_endpoint"), is(base + "/mcp/authorize"));
    assertThat("Should name the token endpoint",
        metadata.getString("token_endpoint"), is(base + "/mcp/token"));
    assertThat("Should name the registration endpoint",
        metadata.getString("registration_endpoint"), is(base + "/mcp/register"));
    assertThat("Should issue codes only",
        metadata.getJsonArray("response_types_supported"), is(JsonArray.of("code")));
    assertThat("Should support code and refresh grants",
        metadata.getJsonArray("grant_types_supported"),
        is(JsonArray.of("authorization_code", "refresh_token")));
    assertThat("Should require S256 PKCE",
        metadata.getJsonArray("code_challenge_methods_supported"), is(JsonArray.of("S256")));
    assertThat("Should serve public clients",
        metadata.getJsonArray("token_endpoint_auth_methods_supported"), is(JsonArray.of("none")));
  }

  @Test
  @SuppressWarnings("unchecked")
  void registersAClientWhoseIdentifierIsItsSealedRegistration() throws Exception {
    HttpResponse<String> response = server.postJson("/mcp/register", new JsonObject()
        .put("client_name", "Test Client")
        .put("redirect_uris", JsonArray.of(REDIRECT_URI))
        .encode());

    assertThat("Should create the client", response.statusCode(), is(201));
    assertThat("Should not be cached",
        response.headers().firstValue("Cache-Control").orElse(""), is("no-store"));
    JsonObject registration = new JsonObject(response.body());
    assertThat("Should echo the redirect URIs",
        registration.getJsonArray("redirect_uris"), is(JsonArray.of(REDIRECT_URI)));
    assertThat("Should register a public client",
        registration.getString("token_endpoint_auth_method"), is("none"));
    assertThat("Should allow code and refresh grants",
        registration.getJsonArray("grant_types"),
        is(JsonArray.of("authorization_code", "refresh_token")));
    assertThat("Should allow the code response type",
        registration.getJsonArray("response_types"), is(JsonArray.of("code")));

    Map<String, Object> sealed = seal.unseal(registration.getString("client_id"), RESOURCE,
        Seal.Use.CLIENT_REGISTRATION);
    assertThat("Client id should carry the redirect URIs",
        (List<Object>) sealed.get("redirect_uris"), contains(REDIRECT_URI));
    assertThat("Should log the registration",
        log.messages(), contains("INFO Registered MCP client Test Client"));
  }

  @Test
  void refusesARegistrationWithoutRedirectUris() throws Exception {
    assertError(server.postJson("/mcp/register", "{\"client_name\":\"Test Client\"}"),
        400, "invalid_redirect_uri");
  }

  @Test
  void refusesARegistrationWithNoRedirectUriListed() throws Exception {
    assertError(server.postJson("/mcp/register", "{\"redirect_uris\":[]}"),
        400, "invalid_redirect_uri");
  }

  @Test
  void refusesARegistrationWhoseRedirectUrisAreNotAList() throws Exception {
    assertError(server.postJson("/mcp/register", "{\"redirect_uris\":\"" + REDIRECT_URI + "\"}"),
        400, "invalid_redirect_uri");
  }

  @Test
  void refusesARegistrationWhoseRedirectUrisAreNotAllText() throws Exception {
    assertError(server.postJson("/mcp/register",
        "{\"redirect_uris\":[\"" + REDIRECT_URI + "\", 7]}"), 400, "invalid_redirect_uri");
  }

  @Test
  void refusesARegistrationThatIsNotJson() throws Exception {
    assertError(server.postJson("/mcp/register", "redirect_uris=" + REDIRECT_URI),
        400, "invalid_client_metadata");
  }

  @Test
  void handsTheSealedRequestToTheSignIn() throws Exception {
    HttpResponse<String> response = server.get(authorizeQuery(register(), REDIRECT_URI,
        CHALLENGE, "S256", CLIENT_STATE));

    assertThat("Should show the sign-in", response.statusCode(), is(200));
    Map<String, Object> request = seal.unseal(sealedRequestIn(response), RESOURCE,
        Seal.Use.AUTHORIZATION_REQUEST);
    assertThat("Should carry the redirect URI", request, hasEntry("redirect_uri", REDIRECT_URI));
    assertThat("Should carry the challenge", request, hasEntry("code_challenge", CHALLENGE));
    assertThat("Should carry the client's state", request, hasEntry("client_state", CLIENT_STATE));
  }

  @Test
  void refusesAnAuthorizationWithoutAClientId() throws Exception {
    assertError(server.get("/mcp/authorize?redirect_uri=" + LocalServer.encode(REDIRECT_URI)
        + "&code_challenge=" + CHALLENGE + "&code_challenge_method=S256"),
        400, "invalid_request");
  }

  @Test
  void refusesAnAuthorizationWithoutARedirectUri() throws Exception {
    assertError(server.get("/mcp/authorize?client_id=" + register()
        + "&code_challenge=" + CHALLENGE + "&code_challenge_method=S256"),
        400, "invalid_request");
  }

  @Test
  void refusesAnAuthorizationForAClientThisServerDidNotRegister() throws Exception {
    String forged = new Seal(new byte[] {1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}).seal(RESOURCE,
        Seal.Use.CLIENT_REGISTRATION, Map.of("redirect_uris", List.of(REDIRECT_URI)), 3600);

    assertError(server.get(authorizeQuery(forged, REDIRECT_URI, CHALLENGE, "S256", CLIENT_STATE)),
        401, "invalid_client");
  }

  @Test
  void refusesAnAuthorizationToARedirectUriTheClientDidNotRegister() throws Exception {
    assertError(server.get(authorizeQuery(register(), "http://127.0.0.1:1/elsewhere",
        CHALLENGE, "S256", CLIENT_STATE)), 400, "invalid_request");
  }

  @Test
  void refusesAnAuthorizationWithoutACodeChallenge() throws Exception {
    assertError(server.get("/mcp/authorize?client_id=" + register()
        + "&redirect_uri=" + LocalServer.encode(REDIRECT_URI) + "&code_challenge_method=S256"),
        400, "invalid_request");
  }

  @Test
  void refusesAnAuthorizationUsingThePlainChallengeMethod() throws Exception {
    assertError(server.get(authorizeQuery(register(), REDIRECT_URI, VERIFIER, "plain",
        CLIENT_STATE)), 400, "invalid_request");
  }

  @Test
  void redirectsTheSignedInUserBackWithACodeAndTheClientsState() throws Exception {
    HttpResponse<String> response = signIn("corey");

    assertThat("Should redirect", response.statusCode(), is(302));
    String location = response.headers().firstValue("Location").orElse("");
    assertThat("Should return to the registered redirect URI",
        location, startsWith(REDIRECT_URI + "?code="));
    Map<String, String> parameters = queryOf(location);
    assertThat("Should return the client's state", parameters, hasEntry("state", CLIENT_STATE));
    assertThat("Should issue a code", parameters.get("code"), matchesPattern("[A-Za-z0-9_-]+"));
  }

  @Test
  void keepsTheQueryOfARedirectUriThatHasOne() throws Exception {
    String redirectUri = REDIRECT_URI + "?session=7";
    HttpResponse<String> response = signIn("corey", redirectUri);

    String location = response.headers().firstValue("Location").orElse("");
    assertThat("Should add the code to the existing query",
        location, startsWith(redirectUri + "&code="));
  }

  @Test
  void exchangesACodeForTokensCarryingTheGrantedCredential() throws Exception {
    HttpResponse<String> response = server.postForm("/mcp/token",
        codeExchange(codeFor("corey"), VERIFIER, REDIRECT_URI));

    assertThat("Should succeed", response.statusCode(), is(200));
    assertThat("Should not be cached",
        response.headers().firstValue("Cache-Control").orElse(""), is("no-store"));
    JsonObject tokens = new JsonObject(response.body());
    assertThat("Should issue bearer tokens", tokens.getString("token_type"), is("Bearer"));
    assertThat("Should last as long as the sign-in granted",
        tokens.getLong("expires_in"), is(FormSignIn.ACCESS_SECONDS));
    assertThat("Access token should carry the access credential",
        seal.unseal(tokens.getString("access_token"), RESOURCE, Seal.Use.ACCESS_TOKEN),
        is(Map.of("user", "corey")));
    assertThat("Refresh token should carry the refresh credential",
        seal.unseal(tokens.getString("refresh_token"), RESOURCE, Seal.Use.REFRESH_TOKEN),
        is(Map.of("user", "corey")));
  }

  @Test
  void refusesACodeWithTheWrongVerifier() throws Exception {
    assertError(server.postForm("/mcp/token",
        codeExchange(codeFor("corey"), VERIFIER + "x", REDIRECT_URI)), 400, "invalid_grant");
  }

  @Test
  void refusesACodeRedeemedForAnotherRedirectUri() throws Exception {
    assertError(server.postForm("/mcp/token",
        codeExchange(codeFor("corey"), VERIFIER, "http://127.0.0.1:1/elsewhere")),
        400, "invalid_grant");
  }

  @Test
  void refusesACodeRedeemedWithoutItsRedirectUri() throws Exception {
    Map<String, String> exchange = codeExchange(codeFor("corey"), VERIFIER, REDIRECT_URI);
    exchange.remove("redirect_uri");

    assertError(server.postForm("/mcp/token", exchange), 400, "invalid_grant");
  }

  @Test
  void refusesAnExpiredCode() throws Exception {
    String expired = seal.seal(RESOURCE, Seal.Use.AUTHORIZATION_CODE, Map.of(), 0);

    HttpResponse<String> response = server.postForm("/mcp/token",
        codeExchange(expired, VERIFIER, REDIRECT_URI));

    assertError(response, 400, "invalid_grant");
    assertThat("Should say why", new JsonObject(response.body()).getString("error_description"),
        is("Value has expired."));
  }

  @Test
  void refusesAnAccessTokenPresentedAsACode() throws Exception {
    String accessToken = seal.seal(RESOURCE, Seal.Use.ACCESS_TOKEN, Map.of("user", "corey"), 3600);

    assertError(server.postForm("/mcp/token", codeExchange(accessToken, VERIFIER, REDIRECT_URI)),
        400, "invalid_grant");
  }

  @Test
  void refusesACodeExchangeWithoutAVerifier() throws Exception {
    Map<String, String> exchange = codeExchange(codeFor("corey"), VERIFIER, REDIRECT_URI);
    exchange.remove("code_verifier");

    assertError(server.postForm("/mcp/token", exchange), 400, "invalid_request");
  }

  @Test
  void renewsTokensFromARefreshToken() throws Exception {
    String refreshToken = seal.seal(RESOURCE, Seal.Use.REFRESH_TOKEN, Map.of("user", "corey"),
        3600);

    HttpResponse<String> response = server.postForm("/mcp/token",
        Map.of("grant_type", "refresh_token", "refresh_token", refreshToken));

    assertThat("Should succeed", response.statusCode(), is(200));
    JsonObject tokens = new JsonObject(response.body());
    assertThat("Access token should carry the renewed credential",
        seal.unseal(tokens.getString("access_token"), RESOURCE, Seal.Use.ACCESS_TOKEN),
        is(Map.of("user", "corey")));
    assertThat("Refresh token should carry the renewed credential",
        seal.unseal(tokens.getString("refresh_token"), RESOURCE, Seal.Use.REFRESH_TOKEN),
        is(Map.of("user", "corey")));
  }

  @Test
  void refusesAnAccessTokenPresentedAsARefreshToken() throws Exception {
    String accessToken = seal.seal(RESOURCE, Seal.Use.ACCESS_TOKEN, Map.of("user", "corey"), 3600);

    assertError(server.postForm("/mcp/token",
        Map.of("grant_type", "refresh_token", "refresh_token", accessToken)),
        400, "invalid_grant");
  }

  @Test
  void refusesARenewalTheSignInNoLongerAccepts() throws Exception {
    String refreshToken = seal.seal(RESOURCE, Seal.Use.REFRESH_TOKEN,
        Map.of("user", FormSignIn.REVOKED), 3600);

    assertError(server.postForm("/mcp/token",
        Map.of("grant_type", "refresh_token", "refresh_token", refreshToken)),
        400, "invalid_grant");
    assertThat("Should log the refused renewal",
        log.messages(), contains("SEVERE Could not renew the grant for /mcp."));
  }

  @Test
  void refusesAnUnsupportedGrantType() throws Exception {
    assertError(server.postForm("/mcp/token", Map.of("grant_type", "client_credentials")),
        400, "unsupported_grant_type");
  }

  private String register() throws Exception {
    HttpResponse<String> response = server.postJson("/mcp/register", new JsonObject()
        .put("redirect_uris", JsonArray.of(REDIRECT_URI, REDIRECT_URI + "?session=7"))
        .encode());
    return new JsonObject(response.body()).getString("client_id");
  }

  private HttpResponse<String> signIn(String user) throws Exception {
    return signIn(user, REDIRECT_URI);
  }

  /** Authorizes a freshly registered client and submits the sign-in form as the user. */
  private HttpResponse<String> signIn(String user, String redirectUri) throws Exception {
    HttpResponse<String> form = server.get(authorizeQuery(register(), redirectUri, CHALLENGE,
        "S256", CLIENT_STATE));
    return server.postForm("/mcp/authorize",
        Map.of(FormSignIn.REQUEST, sealedRequestIn(form), FormSignIn.USER, user));
  }

  private String codeFor(String user) throws Exception {
    return queryOf(signIn(user).headers().firstValue("Location").orElseThrow()).get("code");
  }

  private static String authorizeQuery(String clientId, String redirectUri, String challenge,
      String method, String state) {
    return "/mcp/authorize?response_type=code"
        + "&client_id=" + LocalServer.encode(clientId)
        + "&redirect_uri=" + LocalServer.encode(redirectUri)
        + "&code_challenge=" + LocalServer.encode(challenge)
        + "&code_challenge_method=" + method
        + "&state=" + LocalServer.encode(state);
  }

  private static Map<String, String> codeExchange(String code, String verifier,
      String redirectUri) {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", "authorization_code");
    form.put("code", code);
    form.put("code_verifier", verifier);
    form.put("redirect_uri", redirectUri);
    return form;
  }

  private static String sealedRequestIn(HttpResponse<String> signInPage) {
    Matcher matcher = SEALED_REQUEST.matcher(signInPage.body());
    assertThat("Sign-in page should carry the request", matcher.find(), is(true));
    return matcher.group(1);
  }

  private static Map<String, String> queryOf(String location) {
    Map<String, String> parameters = new LinkedHashMap<>();
    for (String pair : URI.create(location).getRawQuery().split("&")) {
      String[] nameAndValue = pair.split("=", 2);
      parameters.put(nameAndValue[0], URLDecoder.decode(nameAndValue[1], StandardCharsets.UTF_8));
    }
    return parameters;
  }

  private static void assertError(HttpResponse<String> response, int status, String error) {
    assertThat("Should refuse with " + status, response.statusCode(), is(status));
    assertThat("Should be JSON", response.headers().firstValue("Content-Type").orElse(""),
        is("application/json"));
    assertThat("Should name the error",
        new JsonObject(response.body()).getString("error"), is(error));
  }
}
