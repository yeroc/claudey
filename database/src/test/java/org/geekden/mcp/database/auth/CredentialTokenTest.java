package org.geekden.mcp.database.auth;

import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class CredentialTokenTest {

  @Test
  void testEncodedTokenDecodesToSameCredentials() {
    DatabaseCredentials credentials =
        new DatabaseCredentials("jdbc:postgresql://db/app", "alice", "s3cret");

    String token = CredentialToken.encode(credentials);

    assertThat("Token should round-trip",
        CredentialToken.decode(token), is(Optional.of(credentials)));
  }

  @Test
  void testTokenIsUrlSafe() {
    String token = CredentialToken.encode(
        new DatabaseCredentials("jdbc:sqlite:/tmp/a?b=c&d=e", "~~~~", ">>>>???"));

    assertThat("Token should only use base64url characters",
        token, matchesPattern("[A-Za-z0-9_-]+"));
  }

  @Test
  void testGarbageTokenIsRejected() {
    assertThat("Non-base64 token should be rejected",
        CredentialToken.decode("nonsense!"), is(Optional.empty()));
  }

  @Test
  void testTokenWithoutUrlIsRejected() {
    String token = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("{\"username\":\"alice\"}".getBytes(UTF_8));

    assertThat("Token without a database URL should be rejected",
        CredentialToken.decode(token), is(Optional.empty()));
  }

  @Test
  void testTokenWithNonStringUrlIsRejected() {
    String token = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("{\"url\":42}".getBytes(UTF_8));

    assertThat("Token with a non-string database URL should be rejected",
        CredentialToken.decode(token), is(Optional.empty()));
  }

  @Test
  void testTokenThatIsNotJsonIsRejected() {
    String token = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("not json".getBytes(UTF_8));

    assertThat("Token that is not JSON should be rejected",
        CredentialToken.decode(token), is(Optional.empty()));
  }
}
