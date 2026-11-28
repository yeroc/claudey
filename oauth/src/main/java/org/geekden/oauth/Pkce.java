package org.geekden.oauth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * Proof Key for Code Exchange with the S256 method, per RFC 7636: the client proves it is the one
 * that started the authorization by presenting the verifier its challenge was derived from.
 */
final class Pkce {

  private Pkce() {
  }

  static boolean verifies(String codeVerifier, String codeChallenge) {
    return challengeFor(codeVerifier).equals(codeChallenge);
  }

  static String challengeFor(String codeVerifier) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable.", e);
    }
  }
}
