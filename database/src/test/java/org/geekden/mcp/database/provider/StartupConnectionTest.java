package org.geekden.mcp.database.provider;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * Startup with a database configured, as in stdio mode, before any tool is used.
 */
@QuarkusTest
@TestProfile(StartupConnectionTest.Profile.class)
class StartupConnectionTest {

  /** SQLite creates the database file when it first connects. */
  private static final Path DATABASE = Path.of("target", "StartupConnectionTest.db");

  public static class Profile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      try {
        Files.deleteIfExists(DATABASE);
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
      return Map.of("db.jdbc.url", "jdbc:sqlite:" + DATABASE);
    }
  }

  @Test
  void startupOpensNoConnection() {
    assertThat("Startup should not connect to the database", Files.exists(DATABASE), is(false));
  }
}
