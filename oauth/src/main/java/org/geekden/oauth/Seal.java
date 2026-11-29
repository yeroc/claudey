package org.geekden.oauth;

import java.lang.System.Logger.Level;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;

/**
 * Encrypts the values handed to OAuth clients so the server need remember nothing between requests.
 *
 * <p>Authorization codes and access tokens carry the credentials they stand for, and the
 * authorization request's state carries what the client asked for. Sealing them keeps that content
 * private and detects tampering, which lets any instance serve any request without shared storage.
 *
 * <p>Every value is bound to the resource it was issued for and the use it was issued for, so that
 * a value handed out for one purpose, such as an authorization code, is never accepted as
 * another, such as an access token, and a token issued for one endpoint is never accepted by another.
 */
public final class Seal {

  private static final System.Logger LOG = System.getLogger(Seal.class.getName());
  private static final String KEY_VARIABLE = "MCP_SEAL_KEY";
  private static final String ALGORITHM = "AES/GCM/NoPadding";
  private static final int KEY_BYTES = 32;
  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final String EXPIRES_AT = "exp";
  private static final String RESOURCE = "resource";
  private static final String USE = "use";

  /** What a sealed value was issued for. */
  public enum Use {
    AUTHORIZATION_REQUEST,
    AUTHORIZATION_CODE,
    ACCESS_TOKEN,
    REFRESH_TOKEN
  }

  private static final SecureRandom RANDOM = new SecureRandom();

  private final SecretKeySpec key;

  Seal(byte[] key) {
    if (key.length != KEY_BYTES) {
      throw new IllegalArgumentException(
          "A seal key must be " + KEY_BYTES + " bytes, not " + key.length + ".");
    }
    this.key = new SecretKeySpec(key, "AES");
  }

  /**
   * Reads the key from the environment, falling back to a key generated for this process. Values
   * sealed with a generated key stop working when the process restarts or another instance serves
   * the request, so it suits local development only.
   */
  public static Seal fromEnvironment() {
    String configured = System.getenv(KEY_VARIABLE);
    if (configured == null || configured.isBlank()) {
      LOG.log(Level.WARNING, "{0} is not set; sealing with a key generated for this process.",
          KEY_VARIABLE);
      byte[] generated = new byte[KEY_BYTES];
      RANDOM.nextBytes(generated);
      return new Seal(generated);
    }
    return new Seal(Base64.getDecoder().decode(configured));
  }

  public String seal(String resource, Use use, Map<String, Object> payload, long lifetimeSeconds) {
    try {
      Map<String, Object> stamped = new LinkedHashMap<>(payload);
      stamped.put(RESOURCE, resource);
      stamped.put(USE, use.name());
      stamped.put(EXPIRES_AT, System.currentTimeMillis() + lifetimeSeconds * 1000L);

      byte[] iv = new byte[IV_BYTES];
      RANDOM.nextBytes(iv);

      Cipher cipher = Cipher.getInstance(ALGORITHM);
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
      byte[] ciphertext = cipher.doFinal(new JsonObject(stamped).toBuffer().getBytes());

      byte[] sealed = new byte[iv.length + ciphertext.length];
      System.arraycopy(iv, 0, sealed, 0, iv.length);
      System.arraycopy(ciphertext, 0, sealed, iv.length, ciphertext.length);
      return Base64.getUrlEncoder().withoutPadding().encodeToString(sealed);
    } catch (Exception e) {
      throw new IllegalStateException("Could not seal value.", e);
    }
  }

  /**
   * Recovers a sealed payload. Nested objects come back as maps and arrays as lists.
   *
   * @throws InvalidSealException if the value was not sealed by this server, was sealed for another
   *     resource or use, or has expired
   */
  public Map<String, Object> unseal(String value, String resource, Use use) {
    Map<String, Object> payload;
    try {
      byte[] sealed = Base64.getUrlDecoder().decode(value);
      byte[] iv = Arrays.copyOfRange(sealed, 0, IV_BYTES);
      byte[] ciphertext = Arrays.copyOfRange(sealed, IV_BYTES, sealed.length);

      Cipher cipher = Cipher.getInstance(ALGORITHM);
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
      payload = new JsonObject(Buffer.buffer(cipher.doFinal(ciphertext))).getMap();
    } catch (Exception e) {
      throw new InvalidSealException("Value was not sealed by this server.");
    }

    Number expiresAt = (Number) payload.get(EXPIRES_AT);
    if (expiresAt == null || System.currentTimeMillis() >= expiresAt.longValue()) {
      throw new InvalidSealException("Value has expired.");
    }
    if (!resource.equals(payload.get(RESOURCE)) || !use.name().equals(payload.get(USE))) {
      throw new InvalidSealException("Value was not issued for this purpose.");
    }
    payload.remove(EXPIRES_AT);
    payload.remove(RESOURCE);
    payload.remove(USE);
    return payload;
  }

  public static class InvalidSealException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public InvalidSealException(String message) {
      super(message);
    }
  }
}
