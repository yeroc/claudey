package org.geekden.mcp.database.auth;

import org.geekden.oauth.Seal;
import org.jboss.logging.Logger;

import java.util.Base64;

/**
 * The key tokens are sealed with: the base64-encoded 32-byte key in the
 * MCP_SEAL_KEY environment variable, or a key generated at startup when it is
 * not set, in which case tokens stop working when the server restarts.
 */
final class SealKey {

  static final String VARIABLE = "MCP_SEAL_KEY";

  private static final Logger LOG = Logger.getLogger(SealKey.class);

  private SealKey() {
  }

  /**
   * @param configured the value of MCP_SEAL_KEY, or null when it is not set
   * @throws IllegalArgumentException if it is set but is not a base64-encoded 32-byte key
   */
  static Seal seal(String configured) {
    if (configured == null || configured.isBlank()) {
      LOG.warn(VARIABLE + " is not set; sealing with a key generated for this process.");
      return Seal.ephemeral();
    }
    try {
      return Seal.of(Base64.getDecoder().decode(configured));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(VARIABLE + " must be a base64-encoded 32-byte key, such as "
          + "`openssl rand -base64 32` prints: " + e.getMessage(), e);
    }
  }
}
