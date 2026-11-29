package org.geekden.mcp.database.config;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import org.geekden.mcp.database.auth.DatabaseCredentials;
import org.geekden.mcp.database.provider.ConnectionProvider;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.Optional;

/**
 * Logs database connection information at startup.
 * Provides visibility into which database is being used.
 */
@ApplicationScoped
public class DatabaseInfoLogger {

  private static final Logger LOG = Logger.getLogger(DatabaseInfoLogger.class);

  @Inject
  Instance<Connection> connection;

  @Inject
  ConnectionProvider connectionProvider;

  void onStart(@Observes StartupEvent ev) {
    // When serving HTTP, each request brings its own credentials, so there are none at startup
    Optional<DatabaseCredentials> credentials = connectionProvider.credentials();
    if (credentials.isEmpty()) {
      LOG.info("No database configured at startup");
      return;
    }

    try {
      LOG.info("Database URL: " + JdbcUrl.masked(credentials.get().url()));

      try (Connection conn = connection.get()) {
        DatabaseMetaData metaData = conn.getMetaData();
        String productName = metaData.getDatabaseProductName();
        String productVersion = metaData.getDatabaseProductVersion();
        String driverName = metaData.getDriverName();
        String driverVersion = metaData.getDriverVersion();

        LOG.info(String.format("Connected to %s %s (Driver: %s %s)",
            productName, productVersion, driverName, driverVersion));
      }
    } catch (Exception e) {
      LOG.error("Failed to get database info: " + e.getMessage(), e);
    }
  }
}
