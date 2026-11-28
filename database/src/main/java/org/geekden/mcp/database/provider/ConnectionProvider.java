package org.geekden.mcp.database.provider;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import org.geekden.mcp.database.auth.AccessTokenIdentityProvider;
import org.geekden.mcp.database.auth.DatabaseCredentials;
import org.jboss.logging.Logger;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * CDI producer for database connections using HikariCP connection pool.
 * <p>
 * Provides connections via HikariCP with efficient connection pooling
 * and lifecycle management.
 * <p>
 * Where connections come from depends on how the server was launched:
 * <ul>
 *   <li>stdio and CLI modes: one pool configured from DB_URL/DB_USERNAME/DB_PASSWORD</li>
 *   <li>HTTP mode ({@code serve}): one pool per set of credentials, taken from the
 *       bearer token of the HTTP request being served</li>
 * </ul>
 */
@ApplicationScoped
public class ConnectionProvider {

  private static final Logger LOG = Logger.getLogger(ConnectionProvider.class);

  static {
    // Eagerly initialize DriverManager to trigger JDBC 4.0 ServiceLoader
    // This ensures drivers are loaded before first connection attempt
    try {
      DriverManager.getDrivers();
    } catch (Exception e) {
      LOG.warn("Failed to initialize JDBC drivers", e);
    }
  }

  @ConfigProperty(name = "db.jdbc.url")
  Optional<String> configuredUrl;

  @ConfigProperty(name = "db.username")
  Optional<String> username;

  @ConfigProperty(name = "db.password")
  Optional<String> password;

  @ConfigProperty(name = "hikari.maximum-pool-size", defaultValue = "2")
  int maximumPoolSize;

  @ConfigProperty(name = "hikari.pool-name", defaultValue = "DatabaseConnectionPool")
  String poolName;

  @ConfigProperty(name = "quarkus.http.host-enabled")
  boolean servesHttp;

  @Inject
  Instance<SecurityIdentity> identity;

  private HikariDataSource dataSource;

  /** Pools for HTTP requests, keyed by {@link #poolKey} so the map holds no plaintext passwords. */
  private final Map<String, HikariDataSource> requestDataSources = new ConcurrentHashMap<>();

  /**
   * Sanitize JDBC URL for logging by removing embedded credentials.
   * Replaces user:password@host with ***:***@host to prevent credential leaks.
   *
   * @param url The JDBC URL to sanitize
   * @return Sanitized URL safe for logging
   */
  private String sanitizeUrl(String url) {
    if (url == null) {
      return null;
    }
    // Match pattern: ://username:password@ and replace with ://***:***@
    return url.replaceAll("://[^:@]+:[^@]+@", "://***:***@");
  }

  /**
   * Whether connections can be requested: always in HTTP mode (each request
   * brings its own credentials), otherwise only when DB_URL is set.
   */
  public boolean isConfigured() {
    return servesHttp || configuredUrl.filter(url -> !url.isEmpty()).isPresent();
  }

  /**
   * Initialize HikariCP DataSource with configuration.
   * Internal method - not exposed as CDI bean to avoid conflicts.
   */
  private synchronized void initializeDataSource() throws SQLException {
    if (dataSource == null) {
      String url = configuredUrl.orElseThrow(() ->
          new SQLException("No database URL configured (set DB_URL environment variable)")
      );
      dataSource = createDataSource(url, username, password, poolName);
    }
  }

  /**
   * Pool for the credentials carried by the current HTTP request's bearer token.
   */
  private HikariDataSource requestDataSource() throws SQLException {
    DatabaseCredentials credentials = AccessTokenIdentityProvider.credentialsOf(identity.get())
        .orElseThrow(() -> new SQLException("No database credentials on this request"));
    return dataSourceFor(credentials);
  }

  /**
   * Pool for the given credentials, shared by every request that carries them.
   */
  HikariDataSource dataSourceFor(DatabaseCredentials credentials) {
    return requestDataSources.computeIfAbsent(poolKey(credentials), key -> createDataSource(
        credentials.url(),
        Optional.of(credentials.username()).filter(name -> !name.isEmpty()),
        Optional.of(credentials.password()),
        poolName + "-" + (requestDataSources.size() + 1)));
  }

  /**
   * SHA-256 hex digest identifying a set of credentials. Each part is prefixed
   * with its length, so ("ab", "c") and ("a", "bc") give different keys.
   */
  static String poolKey(DatabaseCredentials credentials) {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
    for (String part : List.of(credentials.url(), credentials.username(), credentials.password())) {
      byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
      digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
      digest.update(bytes);
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private HikariDataSource createDataSource(String url, Optional<String> username, Optional<String> password,
      String name) {
    LOG.info("=== Initializing HikariCP connection pool ===");
    LOG.info("Database URL: " + sanitizeUrl(url));
    LOG.info("Pool name: " + name);
    LOG.info("Max pool size: " + maximumPoolSize);

    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(url);

    // Set credentials if provided
    if (username.isPresent()) {
      config.setUsername(username.get());
      config.setPassword(password.orElse(""));
    }

    // Configure pool settings
    config.setMaximumPoolSize(maximumPoolSize);
    // Most sessions never query, so idle connections close after idleTimeout rather than staying open
    config.setMinimumIdle(0);
    config.setPoolName(name);

    HikariDataSource created = new HikariDataSource(config);
    LOG.info("HikariCP connection pool initialized successfully");
    LOG.info("==========================================");
    return created;
  }

  /**
   * CDI producer method for database connections from HikariCP pool.
   * <p>
   * Returns a connection from the connection pool. Connections should be
   * properly closed by the caller to return them to the pool.
   *
   * @return A database connection from the pool
   * @throws SQLException if connection cannot be obtained
   */
  @Produces
  @Dependent
  public Connection produceConnection() throws SQLException {
    HikariDataSource source;
    if (servesHttp) {
      source = requestDataSource();
    } else {
      initializeDataSource();
      source = dataSource;
    }
    LOG.debug("Requesting connection from HikariCP pool '" + source.getPoolName() + "'");
    Connection conn = source.getConnection();
    LOG.debug("Connection obtained successfully (hashCode=" + System.identityHashCode(conn) + ")");
    return conn;
  }

  /**
   * Cleanup method to properly close the HikariCP DataSource on shutdown.
   */
  @PreDestroy
  public void cleanup() {
    if (dataSource != null && !dataSource.isClosed()) {
      LOG.info("Closing HikariCP connection pool");
      dataSource.close();
    }
    requestDataSources.values().forEach(HikariDataSource::close);
  }
}
