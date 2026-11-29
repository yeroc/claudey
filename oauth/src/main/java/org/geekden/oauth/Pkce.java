package org.geekden.oauth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Proof Key for Code Exchange with the S256 method, per RFC 7636: the client proves it is the one
 * that started the authorization by presenting the verifier its challenge was derived from.
 */
final class Pkce {

  /** A verifier is 43 to 128 unreserved characters, per RFC 7636, section 4.1. */
  private static final Pattern VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");

  private Pkce() {
  }

  static boolean isWellFormed(String codeVerifier) {
    return VERIFIER.matcher(codeVerifier).matches();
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
