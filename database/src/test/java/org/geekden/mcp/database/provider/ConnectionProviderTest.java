package org.geekden.mcp.database.provider;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.enterprise.inject.CreationException;
import org.geekden.mcp.database.auth.DatabaseCredentials;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConnectionProviderTest {

  @TempDir
  Path databaseDir;

  private ConnectionProvider provider;

  private String url;

  @BeforeEach
  void createProvider() {
    url = "jdbc:sqlite:" + databaseDir.resolve("pool.db");
    provider = new ConnectionProvider();
    provider.maximumPoolSize = 2;
    provider.poolName = "ConnectionProviderTest";
  }

  @AfterEach
  void closePools() {
    provider.cleanup();
  }

  @Test
  void sameCredentialsShareOnePool() {
    HikariDataSource first = provider.dataSourceFor(new DatabaseCredentials(url, "user", "secret"));
    HikariDataSource second = provider.dataSourceFor(new DatabaseCredentials(url, "user", "secret"));

    assertThat("Same credentials should reuse the pool", second, is(sameInstance(first)));
  }

  @Test
  void differentCredentialsGetDifferentPools() {
    HikariDataSource first = provider.dataSourceFor(new DatabaseCredentials(url, "ab", "c"));
    HikariDataSource second = provider.dataSourceFor(new DatabaseCredentials(url, "a", "bc"));

    assertThat("Different credentials should get their own pool", second, is(not(sameInstance(first))));
  }

  @Test
  void poolsCreatedTogetherHaveDistinctNames() throws Exception {
    int pools = 8;
    ExecutorService executor = Executors.newFixedThreadPool(pools);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<String>> names = new ArrayList<>();
      for (int i = 0; i < pools; i++) {
        DatabaseCredentials credentials = new DatabaseCredentials(url, "user" + i, "");
        names.add(executor.submit(() -> {
          start.await();
          return provider.dataSourceFor(credentials).getPoolName();
        }));
      }
      start.countDown();

      Set<String> distinct = new HashSet<>();
      for (Future<String> name : names) {
        distinct.add(name.get());
      }
      assertThat("Each pool should have its own name", distinct, hasSize(pools));
    } finally {
      executor.shutdown();
    }
  }

  @Test
  void credentialsAreThoseConfiguredWhenNotServingHttp() {
    provider.configuredUrl = Optional.of(url);
    provider.username = Optional.of("user");
    provider.password = Optional.of("secret");

    assertThat("Should connect with DB_URL, DB_USERNAME and DB_PASSWORD",
        provider.credentials(), is(Optional.of(new DatabaseCredentials(url, "user", "secret"))));
  }

  @Test
  void credentialsConfiguredWithoutUsernameOrPasswordHaveThemEmpty() {
    provider.configuredUrl = Optional.of(url);
    provider.username = Optional.empty();
    provider.password = Optional.empty();

    assertThat("Should connect with DB_URL alone",
        provider.credentials(), is(Optional.of(new DatabaseCredentials(url, "", ""))));
  }

  @Test
  void noCredentialsWithoutAConfiguredUrl() {
    provider.username = Optional.empty();
    provider.password = Optional.empty();
    for (Optional<String> unset : List.of(Optional.<String>empty(), Optional.of(""))) {
      provider.configuredUrl = unset;

      assertThat("Should have no credentials", provider.credentials(), is(Optional.empty()));
    }
  }

  @Test
  void connectionComesFromThePoolForTheCredentials() throws Exception {
    provider.configuredUrl = Optional.of(url);
    provider.username = Optional.empty();
    provider.password = Optional.empty();

    try (Connection connection = provider.produceConnection()) {
      assertThat("Connection should be usable", connection.isValid(5), is(true));
      assertThat("Connection should be borrowed from the pool for those credentials",
          provider.dataSourceFor(new DatabaseCredentials(url, "", ""))
              .getHikariPoolMXBean().getActiveConnections(), is(1));
    }
  }

  @Test
  void firstConnectionFromAPoolLogsTheDatabase() throws Exception {
    provider.configuredUrl = Optional.of(url);
    provider.username = Optional.empty();
    provider.password = Optional.empty();

    List<String> logged = new CopyOnWriteArrayList<>();
    Logger logger = Logger.getLogger(ConnectionProvider.class.getName());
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
    try {
      provider.produceConnection().close();
      provider.produceConnection().close();
    } finally {
      logger.removeHandler(capture);
    }

    List<String> connected = logged.stream().filter(line -> line.contains("Connected to")).toList();
    assertThat("Should log the database and driver once, for the pool's first connection",
        connected, contains(matchesPattern("INFO Connected to SQLite \\S+ \\(Driver: SQLite JDBC \\S+\\)")));
  }

  @Test
  void connectionWithoutCredentialsIsRefused() {
    provider.configuredUrl = Optional.empty();

    // CreationException, which CDI passes to callers as it is; it would wrap an SQLException
    CreationException refused = assertThrows(CreationException.class, () -> provider.produceConnection());
    assertThat("Should say there is no database to connect to", refused.getMessage(),
        is("No database configured: set DB_URL, or sign in when serving HTTP"));
  }

  @Test
  void connectionThePoolCannotProvideIsRefusedWithThePoolsMessage() {
    provider.configuredUrl = Optional.of(url);
    provider.username = Optional.empty();
    provider.password = Optional.empty();
    HikariDataSource pool = provider.dataSourceFor(new DatabaseCredentials(url, "", ""));
    pool.close();

    CreationException refused = assertThrows(CreationException.class, () -> provider.produceConnection());
    assertThat("Should give the pool's reason without naming the exception type", refused.getMessage(),
        is("HikariDataSource " + pool + " has been closed."));
    assertThat("Should keep the pool's exception as the cause", refused.getCause(),
        is(instanceOf(SQLException.class)));
  }

  @Test
  void poolKeyIsTheSameForTheSameCredentials() {
    String first = ConnectionProvider.poolKey(new DatabaseCredentials(url, "user", "secret"));
    String second = ConnectionProvider.poolKey(new DatabaseCredentials(url, "user", "secret"));

    assertThat("Pool key for equal credentials", second, is(first));
  }

  @Test
  void poolKeyDistinguishesWhereEachCredentialEnds() {
    String usernameAb = ConnectionProvider.poolKey(new DatabaseCredentials(url, "ab", "c"));
    String usernameA = ConnectionProvider.poolKey(new DatabaseCredentials(url, "a", "bc"));
    String urlEndsLater = ConnectionProvider.poolKey(new DatabaseCredentials(url + "a", "", "bc"));

    assertThat("Pool keys when username and password split differently",
        usernameA, is(not(usernameAb)));
    assertThat("Pool keys when url and username split differently",
        urlEndsLater, is(not(usernameA)));
  }

  @Test
  void poolKeyDoesNotRevealThePassword() {
    String key = ConnectionProvider.poolKey(new DatabaseCredentials(url, "user", "secret"));

    assertThat("Pool key should not contain the password", key, not(containsString("secret")));
    assertThat("Pool key should be a SHA-256 hex digest", key, matchesPattern("[0-9a-f]{64}"));
  }
}
