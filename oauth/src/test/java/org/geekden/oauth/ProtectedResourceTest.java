package org.geekden.oauth;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.net.http.HttpResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

class ProtectedResourceTest {

  private static final String RESOURCE = "/mcp";
  private static final String VALID_TOKEN = "valid-token";

  private final LocalServer server = new LocalServer();

  @BeforeEach
  void start() {
    server.router.get(ProtectedResource.metadataPath(RESOURCE))
        .handler(ProtectedResource.metadata(RESOURCE, RESOURCE));
    server.router.route(RESOURCE)
        .handler(ProtectedResource.requireBearerToken(RESOURCE, VALID_TOKEN::equals))
        .handler(context -> context.end("reached"));
    server.start();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  @Test
  void metadataPathIsTheWellKnownPrefixFollowedByTheResourcePath() {
    assertThat("Should append the resource path to the well-known prefix",
        ProtectedResource.metadataPath("/mcp/health"),
        is("/.well-known/oauth-protected-resource/mcp/health"));
  }

  @Test
  void servesMetadataNamingTheResourceAndItsAuthorizationServer() throws Exception {
    HttpResponse<String> response = server.get("/.well-known/oauth-protected-resource/mcp");

    assertThat("Should succeed", response.statusCode(), is(200));
    assertThat("Should be JSON", response.headers().firstValue("Content-Type").orElse(""),
        is("application/json"));
    JsonObject metadata = new JsonObject(response.body());
    assertThat("Should name the resource by its absolute URL",
        metadata.getString("resource"), is(server.base() + "/mcp"));
    assertThat("Should name the authorization server by its absolute URL",
        metadata.getJsonArray("authorization_servers"), is(JsonArray.of(server.base() + "/mcp")));
    assertThat("Should accept bearer tokens in the header only",
        metadata.getJsonArray("bearer_methods_supported"), is(JsonArray.of("header")));
  }

  @Test
  void challengesARequestWithoutABearerTokenWithTheMetadataLocation() throws Exception {
    HttpResponse<String> response = server.get(RESOURCE);

    assertThat("Should refuse", response.statusCode(), is(401));
    assertThat("Should point at the resource metadata",
        response.headers().firstValue("WWW-Authenticate").orElse(""),
        is("Bearer resource_metadata=\"" + server.base()
            + "/.well-known/oauth-protected-resource/mcp\""));
  }

  @Test
  void challengesARequestWithAnInvalidBearerToken() throws Exception {
    HttpResponse<String> response = server.get(RESOURCE, "Authorization", "Bearer forged");

    assertThat("Should refuse", response.statusCode(), is(401));
    assertThat("Should point at the resource metadata",
        response.headers().firstValue("WWW-Authenticate").orElse(""),
        is("Bearer resource_metadata=\"" + server.base()
            + "/.well-known/oauth-protected-resource/mcp\""));
  }

  @Test
  void challengesARequestWithAnotherAuthorizationScheme() throws Exception {
    HttpResponse<String> response = server.get(RESOURCE, "Authorization", "Basic " + VALID_TOKEN);

    assertThat("Should refuse", response.statusCode(), is(401));
  }

  @Test
  void passesARequestWithAValidBearerTokenWhateverTheSchemeCase() throws Exception {
    HttpResponse<String> response = server.get(RESOURCE, "Authorization", "bearer " + VALID_TOKEN);

    assertThat("Should reach the resource", response.statusCode(), is(200));
    assertThat("Should reach the resource", response.body(), is("reached"));
  }
}
