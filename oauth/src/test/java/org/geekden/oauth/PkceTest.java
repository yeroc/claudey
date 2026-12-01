package org.geekden.oauth;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import org.junit.jupiter.api.Test;

class PkceTest {

  /** The example of RFC 7636, Appendix B. */
  private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
  private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

  @Test
  void derivesTheS256ChallengeOfTheRfcExample() {
    assertThat("Should derive the RFC 7636 example challenge",
        Pkce.challengeFor(VERIFIER), is(CHALLENGE));
  }

  @Test
  void acceptsTheVerifierTheChallengeWasDerivedFrom() {
    assertThat("Should accept the matching verifier",
        Pkce.verifies(VERIFIER, CHALLENGE), is(true));
  }

  @Test
  void refusesAnotherVerifier() {
    assertThat("Should refuse a different verifier",
        Pkce.verifies(VERIFIER + "x", CHALLENGE), is(false));
  }

  @Test
  void refusesTheChallengeItselfPresentedAsTheVerifier() {
    assertThat("Should refuse the plain method",
        Pkce.verifies(CHALLENGE, CHALLENGE), is(false));
  }
}
