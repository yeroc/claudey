package org.geekden.oauth;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

  private final Seal seal = Seal.of(new byte[32]);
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
  void registersAClientWhoseIdentifierIsItsRegistration() throws Exception {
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

    JsonObject clientId = new JsonObject(new String(
        Base64.getUrlDecoder().decode(registration.getString("client_id")),
        StandardCharsets.UTF_8));
    assertThat("Client id should be the registration, in base64url JSON",
        clientId, is(new JsonObject()
            .put("redirect_uris", JsonArray.of(REDIRECT_URI))
            .put("client_name", "Test Client")));
    assertThat("Client id should not be padded",
        registration.getString("client_id"), matchesPattern("[A-Za-z0-9_-]+"));
    assertThat("Should log the registration",
        log.messages(), contains("INFO Registered MCP client Test Client"));
  }

  @Test
  void registersAnUnnamedClientWithoutAName() throws Exception {
    HttpResponse<String> response = server.postJson("/mcp/register", new JsonObject()
        .put("redirect_uris", JsonArray.of(REDIRECT_URI))
        .encode());

    assertThat("Should create the client", response.statusCode(), is(201));
    JsonObject clientId = new JsonObject(new String(Base64.getUrlDecoder().decode(
        new JsonObject(response.body()).getString("client_id")), StandardCharsets.UTF_8));
    assertThat("Client id should carry only the redirect URIs",
        clientId, is(new JsonObject().put("redirect_uris", JsonArray.of(REDIRECT_URI))));
    assertThat("Should log the registration",
        log.messages(), contains("INFO Registered MCP client (unnamed)"));
  }

  @Test
  void acceptsAClientRegisteredWithAServerSealingWithAnotherKey() throws Exception {
    String clientId = register();
    String accessToken = new JsonObject(server.postForm("/mcp/token",
        codeExchange(codeFor("corey"), VERIFIER, REDIRECT_URI)).body()).getString("access_token");

    byte[] otherKey = new byte[32];
    otherKey[0] = 1;
    Seal restartedSeal = Seal.of(otherKey);
    try (LocalServer restarted = new LocalServer()) {
      new AuthorizationServer(restartedSeal, new FormSignIn(), RESOURCE).mount(restarted.router);
      restarted.start();

      HttpResponse<String> response = restarted.get(authorizeQuery(clientId, REDIRECT_URI,
          CHALLENGE, "S256", CLIENT_STATE));

      assertThat("Should show the sign-in to the client registered before",
          response.statusCode(), is(200));
      assertThat("Should carry the request", sealedRequestIn(response), is(notNullValue()));
    }
    Seal.InvalidSealException refused = assertThrows(Seal.InvalidSealException.class,
        () -> restartedSeal.unseal(accessToken, RESOURCE, Seal.Use.ACCESS_TOKEN));
    assertThat("Should still refuse access tokens sealed with the other key",
        refused.getMessage(), is("Value was not sealed by this server."));
  }

  @Test
  void refusesARegistrationWhoseClientNameIsNotText() throws Exception {
    assertError(server.postJson("/mcp/register", new JsonObject()
        .put("client_name", 7)
        .put("redirect_uris", JsonArray.of(REDIRECT_URI))
        .encode()), 400, "invalid_client_metadata");
  }

  @Test
  void refusesARegistrationWhoseClientNameIsTooLong() throws Exception {
    assertError(server.postJson("/mcp/register", new JsonObject()
        .put("client_name", "x".repeat(101))
        .put("redirect_uris", JsonArray.of(REDIRECT_URI))
        .encode()), 400, "invalid_client_metadata");
  }

  @Test
  void registersAClientWhoseClientNameIsAsLongAsAllowed() throws Exception {
    HttpResponse<String> response = server.postJson("/mcp/register", new JsonObject()
        .put("client_name", "x".repeat(100))
        .put("redirect_uris", JsonArray.of(REDIRECT_URI))
        .encode());

    assertThat("Should create the client", response.statusCode(), is(201));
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
  void refusesARegistrationWhoseRedirectUrisAreNotAllAbsoluteUris() throws Exception {
    // A line break could not be sent in the Location header redirecting back to the client
    for (String redirectUri : List.of("http://127.0.0.1:33418/call\r\nback", "/callback",
        "http://127.0.0.1:33418/call back")) {
      JsonObject metadata = new JsonObject()
          .put("redirect_uris", JsonArray.of(REDIRECT_URI, redirectUri));
      assertError(server.postJson("/mcp/register", metadata.encode()), 400, "invalid_redirect_uri");
    }
  }

  @Test
  void refusesARegistrationThatIsNotJson() throws Exception {
    assertError(server.postJson("/mcp/register", "redirect_uris=" + REDIRECT_URI),
        400, "invalid_client_metadata");
  }

  @Test
  void refusesARegistrationThatIsJsonButNotAnObject() throws Exception {
    for (String body : List.of("[1]", "\"x\"", "7")) {
      assertError(server.postJson("/mcp/register", body), 400, "invalid_client_metadata");
    }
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
  void tellsTheSignInWhichClientIsAskingAndWhereItWillReturn() throws Exception {
    AuthorizationRequest request = requestFor("Test Client", REDIRECT_URI);

    assertThat("Should name the client", request.clientName(), is(Optional.of("Test Client")));
    assertThat("Should name where the user returns to",
        request.redirectTarget(), is("http://127.0.0.1:33418"));
  }

  @Test
  void tellsTheSignInAnUnnamedClientHasNoName() throws Exception {
    assertThat("Should name no client",
        requestFor(null, REDIRECT_URI).clientName(), is(Optional.empty()));
  }

  @Test
  void recognisesRedirectsToLoopbackAddresses() throws Exception {
    for (String redirectUri : List.of("http://127.0.0.1:33418/callback",
        "http://localhost:33418/callback", "http://LOCALHOST/callback",
        "http://[::1]:33418/callback")) {
      assertThat(redirectUri + " should be loopback",
          requestFor(null, redirectUri).redirectsToLoopback(), is(true));
    }
  }

  @Test
  void recognisesRedirectsElsewhereAsNotLoopback() throws Exception {
    for (String redirectUri : List.of("https://client.example/callback",
        "http://client.example/callback", "http://127.0.0.2:33418/callback",
        "https://127.0.0.1:33418/callback", "http://localhost.client.example/callback",
        "com.example.app:/callback")) {
      assertThat(redirectUri + " should not be loopback",
          requestFor(null, redirectUri).redirectsToLoopback(), is(false));
    }
  }

  @Test
  void namesTheRedirectTargetByItsHostAloneWhenItHasUserInformation() throws Exception {
    assertThat("Should name the host the user returns to, not what precedes it",
        requestFor(null, "http://trusted.example@127.0.0.1:33418/callback").redirectTarget(),
        is("http://127.0.0.1:33418"));
  }

  @Test
  void namesTheRedirectTargetWithoutAPortWhenItHasNone() throws Exception {
    assertThat("Should name the scheme and host",
        requestFor(null, "https://client.example/callback?session=7").redirectTarget(),
        is("https://client.example"));
  }

  @Test
  void namesTheWholeRedirectUriWhenItHasNoHost() throws Exception {
    assertThat("Should name the redirect URI itself",
        requestFor(null, "com.example.app:/callback").redirectTarget(),
        is("com.example.app:/callback"));
  }

  @Test
  void namesTheWholeRedirectUriWhenItIsNotAUriAndDoesNotTreatItAsLoopback() throws Exception {
    // Registration refuses such redirect URIs, so the request is made here as the server would
    AuthorizationRequest request = new AuthorizationRequest("sealed",
        Map.of(AuthorizationRequest.REDIRECT_URI, "http://127.0.0.1:33418/call back"));

    assertThat("Should name the redirect URI itself",
        request.redirectTarget(), is("http://127.0.0.1:33418/call back"));
    assertThat("Should not be loopback", request.redirectsToLoopback(), is(false));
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
  void refusesAnAuthorizationForAClientIdThatIsNotARegistration() throws Exception {
    assertError(server.get(authorizeQuery("not a registration!", REDIRECT_URI, CHALLENGE, "S256",
        CLIENT_STATE)), 401, "invalid_client");
  }

  @Test
  void refusesAnAuthorizationForAClientIdThatIsNotJson() throws Exception {
    assertError(server.get(authorizeQuery(clientIdOf("redirect_uris=" + REDIRECT_URI),
        REDIRECT_URI, CHALLENGE, "S256", CLIENT_STATE)), 401, "invalid_client");
  }

  @Test
  void refusesAnAuthorizationForAClientIdWithoutRedirectUris() throws Exception {
    assertError(server.get(authorizeQuery(clientIdOf("{\"client_name\":\"Test Client\"}"),
        REDIRECT_URI, CHALLENGE, "S256", CLIENT_STATE)), 401, "invalid_client");
  }

  @Test
  void refusesAnAuthorizationForAClientIdWithATooLongClientName() throws Exception {
    String registration = new JsonObject()
        .put("redirect_uris", JsonArray.of(REDIRECT_URI))
        .put("client_name", "x".repeat(101))
        .encode();

    assertError(server.get(authorizeQuery(clientIdOf(registration), REDIRECT_URI, CHALLENGE,
        "S256", CLIENT_STATE)), 401, "invalid_client");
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
  void refusesAnAuthorizationForAResponseTypeOtherThanCode() throws Exception {
    String query = authorizeQuery(register(), REDIRECT_URI, CHALLENGE, "S256", CLIENT_STATE)
        .replace("response_type=code", "response_type=token");

    assertError(server.get(query), 400, "unsupported_response_type");
  }

  @Test
  void refusesAnAuthorizationWithoutAResponseType() throws Exception {
    String query = authorizeQuery(register(), REDIRECT_URI, CHALLENGE, "S256", CLIENT_STATE)
        .replace("response_type=code&", "");

    assertError(server.get(query), 400, "invalid_request");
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
  void refusesACodeVerifierThatIsNotOfTheFormRfc7636Requires() throws Exception {
    // Each of these is refused even though its challenge matches
    for (String verifier : List.of("x".repeat(42), "x".repeat(129), "x".repeat(42) + "!")) {
      HttpResponse<String> form = server.get(authorizeQuery(register(), REDIRECT_URI,
          Pkce.challengeFor(verifier), "S256", CLIENT_STATE));
      HttpResponse<String> signedIn = server.postForm("/mcp/authorize",
          Map.of(FormSignIn.REQUEST, sealedRequestIn(form), FormSignIn.USER, "corey"));
      String code = queryOf(signedIn.headers().firstValue("Location").orElseThrow()).get("code");

      assertError(server.postForm("/mcp/token", codeExchange(code, verifier, REDIRECT_URI)),
          400, "invalid_grant");
    }
  }

  @Test
  void acceptsCodeVerifiersAtTheLengthsRfc7636Allows() throws Exception {
    String unreserved = "AZaz09-._~";
    for (String verifier : List.of(unreserved.repeat(5).substring(0, 43),
        unreserved.repeat(13).substring(0, 128))) {
      HttpResponse<String> form = server.get(authorizeQuery(register(), REDIRECT_URI,
          Pkce.challengeFor(verifier), "S256", CLIENT_STATE));
      HttpResponse<String> signedIn = server.postForm("/mcp/authorize",
          Map.of(FormSignIn.REQUEST, sealedRequestIn(form), FormSignIn.USER, "corey"));
      String code = queryOf(signedIn.headers().firstValue("Location").orElseThrow()).get("code");

      assertThat("Should exchange the code for a verifier of length " + verifier.length(),
          server.postForm("/mcp/token", codeExchange(code, verifier, REDIRECT_URI)).statusCode(),
          is(200));
    }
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

  /**
   * Registers a client under the name, if any, and recovers the request its authorization hands
   * the sign-in.
   */
  private AuthorizationRequest requestFor(String clientName, String redirectUri)
      throws Exception {
    JsonObject metadata = new JsonObject().put("redirect_uris", JsonArray.of(redirectUri));
    if (clientName != null) {
      metadata.put("client_name", clientName);
    }
    String clientId = new JsonObject(server.postJson("/mcp/register", metadata.encode()).body())
        .getString("client_id");
    HttpResponse<String> form = server.get(authorizeQuery(clientId, redirectUri, CHALLENGE,
        "S256", CLIENT_STATE));
    return authorization.request(sealedRequestIn(form));
  }

  private static String clientIdOf(String registration) {
    return Base64.getUrlEncoder().withoutPadding()
        .encodeToString(registration.getBytes(StandardCharsets.UTF_8));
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
