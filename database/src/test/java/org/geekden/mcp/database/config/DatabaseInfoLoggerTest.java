package org.geekden.mcp.database.config;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * What is logged about the database at startup when serving HTTP, where each
 * request brings its own database credentials, while DB_URL is also set.
 */
@QuarkusTest
@TestProfile(DatabaseInfoLoggerTest.Profile.class)
class DatabaseInfoLoggerTest {

  /**
   * Runs as the {@code serve} subcommand would with DB_URL exported.
   */
  public static class Profile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      return Map.of(
          "quarkus.http.host-enabled", "true",
          "db.jdbc.url", "jdbc:sqlite:target/DatabaseInfoLoggerTest.db"
      );
    }
  }

  @Inject
  DatabaseInfoLogger databaseInfoLogger;

  @Test
  void startupWhileServingHttpLogsNoError() {
    List<String> logged = new CopyOnWriteArrayList<>();
    Logger logger = Logger.getLogger(DatabaseInfoLogger.class.getName());
    Handler capture = new Handler() {
      @Override
      public void publish(LogRecord record) {
        logged.add(record.getLevel() + " " + record.getMessage());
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
      // As at startup: outside any HTTP request
      databaseInfoLogger.onStart(null);
    } finally {
      logger.removeHandler(capture);
      logger.setUseParentHandlers(true);
    }

    assertThat("Should log that no database is configured until a request brings one",
        logged, contains("INFO No database configured at startup"));
  }
}
