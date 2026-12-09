package org.geekden.mcp.database.provider;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.CreationException;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import org.geekden.mcp.database.auth.AccessTokenIdentityProvider;
import org.geekden.mcp.database.auth.DatabaseCredentials;
import org.geekden.mcp.database.config.JdbcUrl;
import org.jboss.logging.Logger;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * CDI producer for database connections using HikariCP connection pool.
 * <p>
 * Provides connections via HikariCP with efficient connection pooling
 * and lifecycle management.
 * <p>
 * Connections are opened with the {@link #credentials()} of the moment, which
 * depend on how the server was launched:
 * <ul>
 *   <li>stdio and CLI modes: those configured by DB_URL/DB_USERNAME/DB_PASSWORD</li>
 *   <li>HTTP mode ({@code serve}): those carried by the bearer token of the HTTP
 *       request being served</li>
 * </ul>
 * Each set of credentials has its own pool, shared by every connection opened with them.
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

  /** Pools keyed by {@link #poolKey} so the map holds no plaintext passwords. */
  private final Map<String, HikariDataSource> dataSources = new ConcurrentHashMap<>();

  /** Numbers the pools, so each has its own name. */
  private final AtomicInteger poolNumber = new AtomicInteger();

  /**
   * The credentials connections are opened with now: in HTTP mode those the
   * current request's access token carries, otherwise those configured by
   * DB_URL/DB_USERNAME/DB_PASSWORD.
   *
   * @return the credentials, or empty when there is no database to connect to,
   *     such as when DB_URL is not set or outside an HTTP request
   */
  public Optional<DatabaseCredentials> credentials() {
    if (servesHttp) {
      return AccessTokenIdentityProvider.credentialsOf(identity.get());
    }
    return configuredUrl.filter(url -> !url.isEmpty())
        .map(url -> new DatabaseCredentials(url, username.orElse(""), password.orElse("")));
  }

  /**
   * Pool for the given credentials, shared by every connection opened with them.
   */
  HikariDataSource dataSourceFor(DatabaseCredentials credentials) {
    return dataSources.computeIfAbsent(poolKey(credentials),
        key -> createDataSource(credentials, poolName + "-" + poolNumber.incrementAndGet()));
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

  private HikariDataSource createDataSource(DatabaseCredentials credentials, String name) {
    LOG.info("=== Initializing HikariCP connection pool ===");
    LOG.info("Database URL: " + JdbcUrl.masked(credentials.url()));
    LOG.info("Pool name: " + name);
    LOG.info("Max pool size: " + maximumPoolSize);

    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(credentials.url());

    // Set credentials if provided
    if (!credentials.username().isEmpty()) {
      config.setUsername(credentials.username());
      config.setPassword(credentials.password());
    }

    // Configure pool settings
    config.setMaximumPoolSize(maximumPoolSize);
    // Most sessions never query, so idle connections close after idleTimeout rather than staying open
    config.setMinimumIdle(0);
    config.setPoolName(name);

    HikariDataSource created = new HikariDataSource(config);
    LOG.info("HikariCP connection pool initialized successfully");
    LOG.info("==========================================");
    logDatabase(created);
    return created;
  }

  /**
   * Logs which database and driver a pool connects to. The connection borrowed
   * for this stays in the pool for the caller about to use it.
   */
  private static void logDatabase(HikariDataSource source) {
    try (Connection conn = source.getConnection()) {
      DatabaseMetaData metaData = conn.getMetaData();
      LOG.info(String.format("Connected to %s %s (Driver: %s %s)",
          metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
          metaData.getDriverName(), metaData.getDriverVersion()));
    } catch (SQLException e) {
      LOG.warn("Failed to get database info: " + e.getMessage());
    }
  }

  /**
   * CDI producer method for database connections from HikariCP pool.
   * <p>
   * Returns a connection from the connection pool. Connections should be
   * properly closed by the caller to return them to the pool.
   *
   * Failures are thrown as {@link CreationException}, whose message callers can
   * show as it is: CDI passes it on unchanged, while it would wrap a checked
   * exception in one whose message starts with the wrapped exception's type.
   *
   * @return A database connection from the pool
   * @throws CreationException if there is no database to connect to, or the
   *     pool cannot provide a connection
   */
  @Produces
  @Dependent
  public Connection produceConnection() {
    DatabaseCredentials credentials = credentials().orElseThrow(() ->
        new CreationException("No database configured: set DB_URL, or sign in when serving HTTP"));
    HikariDataSource source = dataSourceFor(credentials);
    LOG.debug("Requesting connection from HikariCP pool '" + source.getPoolName() + "'");
    Connection conn;
    try {
      conn = source.getConnection();
    } catch (SQLException e) {
      throw new CreationException(e.getMessage(), e);
    }
    LOG.debug("Connection obtained successfully (hashCode=" + System.identityHashCode(conn) + ")");
    return conn;
  }

  /**
   * Cleanup method to properly close the HikariCP DataSources on shutdown.
   */
  @PreDestroy
  public void cleanup() {
    if (!dataSources.isEmpty()) {
      LOG.info("Closing HikariCP connection pools");
    }
    dataSources.values().forEach(HikariDataSource::close);
  }
}
