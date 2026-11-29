package org.geekden.oauth;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SealTest {

  private static final String HEALTH = "/mcp/health";
  private static final String MAIL = "/mcp/mail/corey@yeroc.ca";
  private static final long HOUR = 3600;

  private final Seal seal = new Seal(new byte[32]);

  @Test
  void unsealsWhatItSealedForTheSameResourceAndUse() {
    String token = seal.seal(HEALTH, Seal.Use.ACCESS_TOKEN, Map.of("credential", "secret"), HOUR);

    assertThat("Should recover exactly the sealed payload",
        seal.unseal(token, HEALTH, Seal.Use.ACCESS_TOKEN), is(Map.of("credential", "secret")));
  }

  @Test
  @SuppressWarnings("unchecked")
  void unsealsNestedMapsAndLists() {
    String token = seal.seal(HEALTH, Seal.Use.AUTHORIZATION_CODE, Map.of(
        "access", Map.of("user", "corey"),
        "redirect_uris", List.of("http://localhost/callback")), HOUR);

    Map<String, Object> payload = seal.unseal(token, HEALTH, Seal.Use.AUTHORIZATION_CODE);

    assertThat("Should recover a nested map as a map",
        (Map<String, Object>) payload.get("access"), hasEntry("user", "corey"));
    assertThat("Should recover a nested list as a list",
        (List<Object>) payload.get("redirect_uris"), contains("http://localhost/callback"));
  }

  @Test
  void refusesAnAuthorizationCodePresentedAsAnAccessToken() {
    String code = seal.seal(HEALTH, Seal.Use.AUTHORIZATION_CODE, Map.of(), HOUR);

    Seal.InvalidSealException refused = assertThrows(Seal.InvalidSealException.class,
        () -> seal.unseal(code, HEALTH, Seal.Use.ACCESS_TOKEN));
    assertThat("Should name the wrong purpose",
        refused.getMessage(), is("Value was not issued for this purpose."));
  }

  @Test
  void refusesARefreshTokenPresentedAsAnAccessToken() {
    String refreshToken = seal.seal(HEALTH, Seal.Use.REFRESH_TOKEN, Map.of(), HOUR);

    Seal.InvalidSealException refused = assertThrows(Seal.InvalidSealException.class,
        () -> seal.unseal(refreshToken, HEALTH, Seal.Use.ACCESS_TOKEN));
    assertThat("Should name the wrong purpose",
        refused.getMessage(), is("Value was not issued for this purpose."));
  }

  @Test
  void refusesAnAccessTokenIssuedForAnotherResource() {
    String token = seal.seal(HEALTH, Seal.Use.ACCESS_TOKEN, Map.of(), HOUR);

    Seal.InvalidSealException refused = assertThrows(Seal.InvalidSealException.class,
        () -> seal.unseal(token, MAIL, Seal.Use.ACCESS_TOKEN));
    assertThat("Should name the wrong purpose",
        refused.getMessage(), is("Value was not issued for this purpose."));
  }

  @Test
  void refusesAnExpiredValue() {
    String token = seal.seal(HEALTH, Seal.Use.ACCESS_TOKEN, Map.of(), 0);

    Seal.InvalidSealException refused = assertThrows(Seal.InvalidSealException.class,
        () -> seal.unseal(token, HEALTH, Seal.Use.ACCESS_TOKEN));
    assertThat("Should report expiry", refused.getMessage(), is("Value has expired."));
  }

  @Test
  void refusesAValueSealedWithAnotherKey() {
    byte[] otherKey = new byte[32];
    otherKey[0] = 1;
    String token = new Seal(otherKey).seal(HEALTH, Seal.Use.ACCESS_TOKEN, Map.of(), HOUR);

    Seal.InvalidSealException refused = assertThrows(Seal.InvalidSealException.class,
        () -> seal.unseal(token, HEALTH, Seal.Use.ACCESS_TOKEN));
    assertThat("Should report a foreign value",
        refused.getMessage(), is("Value was not sealed by this server."));
  }

  @Test
  void refusesAKeyThatIsNot32Bytes() {
    for (int length : new int[] {16, 24, 31, 33}) {
      IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
          () -> new Seal(new byte[length]));
      assertThat("Should name the required and given lengths", refused.getMessage(),
          is("A seal key must be 32 bytes, not " + length + "."));
    }
  }

  @Test
  void refusesAValueThatIsNotBase64() {
    Seal.InvalidSealException refused = assertThrows(Seal.InvalidSealException.class,
        () -> seal.unseal("not a sealed value!", HEALTH, Seal.Use.ACCESS_TOKEN));
    assertThat("Should report a foreign value",
        refused.getMessage(), is("Value was not sealed by this server."));
  }
}
