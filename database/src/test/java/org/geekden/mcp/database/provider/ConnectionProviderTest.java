package org.geekden.mcp.database.provider;

import com.zaxxer.hikari.HikariDataSource;
import org.geekden.mcp.database.auth.DatabaseCredentials;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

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
