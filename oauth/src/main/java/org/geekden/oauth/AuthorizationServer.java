package org.geekden.oauth;

import java.lang.System.Logger.Level;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import io.vertx.core.http.HttpHeaders;
import io.vertx.core.json.DecodeException;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;

/**
 * The OAuth authorization server MCP clients obtain tokens from.
 *
 * <p>Clients register here and are sent to sign in however the endpoint's {@link SignIn} asks. The
 * tokens they receive are this server's own, and carry the credential the sign-in granted, sealed,
 * so nothing is stored.
 */
public final class AuthorizationServer {

  private static final System.Logger LOG = System.getLogger(AuthorizationServer.class.getName());

  private static final String REDIRECT_URI = AuthorizationRequest.REDIRECT_URI;
  private static final String CODE_CHALLENGE = "code_challenge";
  private static final String CLIENT_STATE = "client_state";
  private static final String ACCESS = "access";
  private static final String REFRESH = "refresh";
  private static final String EXPIRES_IN = "expires_in";
  private static final String REDIRECT_URIS = ClientRegistration.REDIRECT_URIS;

  private static final long AUTHORIZATION_REQUEST_SECONDS = 600;
  private static final long AUTHORIZATION_CODE_SECONDS = 60;
  private static final long REFRESH_TOKEN_SECONDS = 180 * 24 * 60 * 60L;
  private static final long REQUEST_BODY_LIMIT_BYTES = 64 * 1024;

  private final Seal seal;
  private final SignIn signIn;
  private final String resourcePath;

  public AuthorizationServer(Seal seal, SignIn signIn, String resourcePath) {
    this.seal = seal;
    this.signIn = signIn;
    this.resourcePath = resourcePath;
  }

  public String authorizePath() {
    return resourcePath + "/authorize";
  }

  public String tokenPath() {
    return resourcePath + "/token";
  }

  public String registerPath() {
    return resourcePath + "/register";
  }

  public String metadataPath() {
    return "/.well-known/oauth-authorization-server" + resourcePath;
  }

  /**
   * Serves the metadata, registration, authorization and token endpoints on the router. Renewals
   * at the token endpoint run on a worker thread, since the sign-in may block to check the
   * credential.
   */
  public void mount(Router router) {
    router.get(metadataPath()).handler(this::metadata);
    router.post(registerPath()).handler(requestBody()).handler(this::register);
    router.get(authorizePath()).handler(this::authorize);
    router.post(tokenPath()).handler(requestBody()).blockingHandler(this::token, false);
  }

  private void metadata(RoutingContext context) {
    String base = BaseUrl.of(context);
    json(context, 200, new JsonObject()
        .put("issuer", base + resourcePath)
        .put("authorization_endpoint", base + authorizePath())
        .put("token_endpoint", base + tokenPath())
        .put("registration_endpoint", base + registerPath())
        .put("response_types_supported", JsonArray.of("code"))
        .put("grant_types_supported", JsonArray.of("authorization_code", "refresh_token"))
        .put("code_challenge_methods_supported", JsonArray.of("S256"))
        .put("token_endpoint_auth_methods_supported", JsonArray.of("none")));
  }

  /** Registers a client, per RFC 7591, identified by its {@link ClientRegistration}. */
  private void register(RoutingContext context) {
    JsonObject request;
    try {
      request = Optional.ofNullable(context.body().asJsonObject()).orElseGet(JsonObject::new);
    } catch (DecodeException | ClassCastException e) {
      // asJsonObject throws ClassCastException for JSON that is not an object, such as an array
      error(context, 400, "invalid_client_metadata", "The registration must be a JSON object.");
      return;
    }

    ClientRegistration registration;
    try {
      registration = ClientRegistration.from(request);
    } catch (ClientRegistration.InvalidRegistrationException e) {
      error(context, 400, e.error(), e.getMessage());
      return;
    }
    LOG.log(Level.INFO, "Registered MCP client {0}",
        Objects.requireNonNullElse(registration.clientName(), "(unnamed)"));

    json(context, 201, new JsonObject()
        .put("client_id", registration.clientId())
        .put(REDIRECT_URIS, new JsonArray(new ArrayList<>(registration.redirectUris())))
        .put("token_endpoint_auth_method", "none")
        .put("grant_types", JsonArray.of("authorization_code", "refresh_token"))
        .put("response_types", JsonArray.of("code")));
  }

  /** Sends the user to sign in, remembering the client's request in the state passed along. */
  private void authorize(RoutingContext context) {
    String clientId = query(context, "client_id");
    String redirectUri = query(context, REDIRECT_URI);
    String codeChallenge = query(context, CODE_CHALLENGE);

    if (clientId == null || redirectUri == null) {
      error(context, 400, "invalid_request", "client_id and redirect_uri are required.");
      return;
    }
    if (codeChallenge == null || !"S256".equals(query(context, "code_challenge_method"))) {
      error(context, 400, "invalid_request",
          "A code_challenge using the S256 method is required.");
      return;
    }

    ClientRegistration registration;
    try {
      registration = ClientRegistration.fromClientId(clientId);
    } catch (ClientRegistration.InvalidRegistrationException e) {
      error(context, 401, e.error(), e.getMessage());
      return;
    }
    if (!registration.redirectUris().contains(redirectUri)) {
      error(context, 400, "invalid_request",
          "redirect_uri does not match the client's registration.");
      return;
    }
    String responseType = query(context, "response_type");
    if (responseType == null) {
      error(context, 400, "invalid_request", "response_type is required.");
      return;
    }
    if (!"code".equals(responseType)) {
      error(context, 400, "unsupported_response_type", "The only supported response_type is code.");
      return;
    }

    Map<String, Object> state = new LinkedHashMap<>();
    state.put(REDIRECT_URI, redirectUri);
    state.put(CODE_CHALLENGE, codeChallenge);
    state.put(CLIENT_STATE, Optional.ofNullable(query(context, "state")).orElse(""));
    if (registration.clientName() != null) {
      state.put(AuthorizationRequest.CLIENT_NAME, registration.clientName());
    }

    try {
      signIn.begin(context, new AuthorizationRequest(seal.seal(resourcePath,
          Seal.Use.AUTHORIZATION_REQUEST, state, AUTHORIZATION_REQUEST_SECONDS), state));
    } catch (Exception e) {
      context.fail(e);
    }
  }

  /** Exchanges this server's authorization code, or refresh token, for its own access token. */
  private void token(RoutingContext context) {
    String grantType = form(context, "grant_type");

    if ("authorization_code".equals(grantType)) {
      exchangeAuthorizationCode(context);
    } else if ("refresh_token".equals(grantType)) {
      exchangeRefreshToken(context);
    } else {
      error(context, 400, "unsupported_grant_type",
          "Supported grant types are authorization_code and refresh_token.");
    }
  }

  @SuppressWarnings("unchecked")
  private void exchangeAuthorizationCode(RoutingContext context) {
    String code = form(context, "code");
    String verifier = form(context, "code_verifier");
    if (code == null || verifier == null) {
      error(context, 400, "invalid_request", "code and code_verifier are required.");
      return;
    }
    if (!Pkce.isWellFormed(verifier)) {
      error(context, 400, "invalid_grant",
          "code_verifier must be 43 to 128 letters, digits, or the characters -._~.");
      return;
    }

    Map<String, Object> granted;
    try {
      granted = seal.unseal(code, resourcePath, Seal.Use.AUTHORIZATION_CODE);
    } catch (Seal.InvalidSealException e) {
      error(context, 400, "invalid_grant", e.getMessage());
      return;
    }

    if (!Pkce.verifies(verifier, String.valueOf(granted.get(CODE_CHALLENGE)))) {
      error(context, 400, "invalid_grant",
          "code_verifier does not match the challenge the code was issued for.");
      return;
    }
    if (!granted.get(REDIRECT_URI).equals(form(context, REDIRECT_URI))) {
      error(context, 400, "invalid_grant",
          "redirect_uri does not match the one the code was issued for.");
      return;
    }

    issueTokens(context, new Grant(
        (Map<String, Object>) granted.get(ACCESS),
        (Map<String, Object>) granted.get(REFRESH),
        ((Number) granted.get(EXPIRES_IN)).longValue()));
  }

  private void exchangeRefreshToken(RoutingContext context) {
    String refreshToken = form(context, "refresh_token");
    if (refreshToken == null) {
      error(context, 400, "invalid_request", "refresh_token is required.");
      return;
    }

    Map<String, Object> credential;
    try {
      credential = seal.unseal(refreshToken, resourcePath, Seal.Use.REFRESH_TOKEN);
    } catch (Seal.InvalidSealException e) {
      error(context, 400, "invalid_grant", e.getMessage());
      return;
    }

    Grant renewed;
    try {
      renewed = signIn.refresh(context, credential);
    } catch (Exception e) {
      LOG.log(Level.ERROR, "Could not renew the grant for " + resourcePath + ".", e);
      error(context, 400, "invalid_grant",
          "The credential behind this refresh token is no longer valid.");
      return;
    }
    issueTokens(context, renewed);
  }

  private void issueTokens(RoutingContext context, Grant grant) {
    String accessToken = seal.seal(resourcePath, Seal.Use.ACCESS_TOKEN, grant.access(),
        grant.expiresIn());
    String refreshToken = seal.seal(resourcePath, Seal.Use.REFRESH_TOKEN, grant.refresh(),
        REFRESH_TOKEN_SECONDS);

    json(context, 200, new JsonObject()
        .put("access_token", accessToken)
        .put("token_type", "Bearer")
        .put("expires_in", grant.expiresIn())
        .put("refresh_token", refreshToken));
  }

  /**
   * Recovers the request a sign-in carried along.
   *
   * @throws Seal.InvalidSealException if this server did not seal it as a request, or it expired
   */
  public AuthorizationRequest request(String state) {
    return new AuthorizationRequest(state, seal.unseal(state == null ? "" : state, resourcePath,
        Seal.Use.AUTHORIZATION_REQUEST));
  }

  /** Sends the client back with an authorization code standing for what the sign-in granted. */
  public void complete(RoutingContext context, AuthorizationRequest request, Grant grant) {
    String redirectUri = request.redirectUri();

    Map<String, Object> granted = new LinkedHashMap<>();
    granted.put(ACCESS, grant.access());
    granted.put(REFRESH, grant.refresh());
    granted.put(EXPIRES_IN, grant.expiresIn());
    granted.put(CODE_CHALLENGE, request.content().get(CODE_CHALLENGE));
    granted.put(REDIRECT_URI, redirectUri);
    String code = seal.seal(resourcePath, Seal.Use.AUTHORIZATION_CODE, granted,
        AUTHORIZATION_CODE_SECONDS);

    String separator = redirectUri.contains("?") ? "&" : "?";
    context.response()
        .setStatusCode(302)
        .putHeader(HttpHeaders.LOCATION, redirectUri + separator
            + "code=" + encode(code)
            + "&state=" + encode(String.valueOf(request.content().get(CLIENT_STATE))))
        .end();
  }

  /** Reads bodies of a size registrations and token requests need, without storing uploads. */
  private static BodyHandler requestBody() {
    return BodyHandler.create(false).setBodyLimit(REQUEST_BODY_LIMIT_BYTES);
  }

  private static String query(RoutingContext context, String name) {
    return context.queryParams().get(name);
  }

  private static String form(RoutingContext context, String name) {
    return context.request().getFormAttribute(name);
  }

  private static void json(RoutingContext context, int status, JsonObject body) {
    context.response()
        .setStatusCode(status)
        .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
        .putHeader(HttpHeaders.CACHE_CONTROL, "no-store")
        .end(body.encode());
  }

  private static void error(RoutingContext context, int status, String code, String message) {
    json(context, status, new JsonObject().put("error", code).put("error_description", message));
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
