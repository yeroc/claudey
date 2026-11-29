package org.geekden.mcp.database.auth;

import org.geekden.oauth.Seal;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The seal tokens are sealed with, made from the MCP_SEAL_KEY environment
 * variable.
 */
class SealKeyTest {

  private static final String RESOURCE = "/mcp";

  @Test
  void configuredKeySealsLikeASealWithThatKey() {
    byte[] key = new byte[32];
    key[0] = 9;

    String token = SealKey.seal(Base64.getEncoder().encodeToString(key))
        .seal(RESOURCE, Seal.Use.ACCESS_TOKEN, Map.of("user", "corey"), 3600);

    assertThat("A seal with the same key should unseal it",
        Seal.of(key).unseal(token, RESOURCE, Seal.Use.ACCESS_TOKEN), is(Map.of("user", "corey")));
  }

  @Test
  void keyOfTheWrongLengthIsRefusedNamingTheVariable() {
    String sixteenBytes = Base64.getEncoder().encodeToString(new byte[16]);

    SealKey.InvalidSealKeyException refused = assertThrows(SealKey.InvalidSealKeyException.class,
        () -> SealKey.seal(sixteenBytes));
    assertThat("Should say what MCP_SEAL_KEY must be", refused.getMessage(),
        is("MCP_SEAL_KEY must be a base64-encoded 32-byte key, such as `openssl rand -base64 32` "
            + "prints: A seal key must be 32 bytes, not 16."));
  }

  @Test
  void keyThatIsNotBase64IsRefusedNamingTheVariable() {
    SealKey.InvalidSealKeyException refused = assertThrows(SealKey.InvalidSealKeyException.class,
        () -> SealKey.seal("not base64!"));
    assertThat("Should say what MCP_SEAL_KEY must be", refused.getMessage(),
        startsWith("MCP_SEAL_KEY must be a base64-encoded 32-byte key, such as `openssl rand "
            + "-base64 32` prints: "));
  }

  @Test
  void unsetKeyGeneratesOneAndWarns() {
    List<String> warnings = new CopyOnWriteArrayList<>();
    Logger logger = Logger.getLogger(SealKey.class.getName());
    Handler capture = new Handler() {
      @Override
      public void publish(LogRecord record) {
        warnings.add(record.getLevel() + " " + record.getMessage());
      }

      @Override
      public void flush() {
      }

      @Override
      public void close() {
      }
    };
    logger.addHandler(capture);
    logger.setUseParentHandlers(false);
    try {
      for (String unset : new String[] {null, "", " "}) {
        Seal seal = SealKey.seal(unset);
        String token = seal.seal(RESOURCE, Seal.Use.ACCESS_TOKEN, Map.of("user", "corey"), 3600);
        assertThat("Generated key should unseal what it sealed",
            seal.unseal(token, RESOURCE, Seal.Use.ACCESS_TOKEN), is(Map.of("user", "corey")));
      }
    } finally {
      logger.removeHandler(capture);
      logger.setUseParentHandlers(true);
    }

    String warning = "WARN MCP_SEAL_KEY is not set; sealing with a key generated for this process.";
    assertThat("Should warn each time that tokens will not survive a restart",
        warnings, contains(warning, warning, warning));
  }
}
