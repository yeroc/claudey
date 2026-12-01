package org.geekden.mcp;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.geekden.mcp.cli.CapturingOutput;
import org.geekden.mcp.cli.IntrospectCommand;
import org.geekden.mcp.cli.QueryCommand;
import org.geekden.mcp.database.DatabaseMcpTools;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * What the CLI commands and MCP tools report when there is no database to connect to.
 */
@QuarkusTest
@TestProfile(UnconfiguredDatabaseTest.Profile.class)
class UnconfiguredDatabaseTest {

  private static final String NO_DATABASE = "No database configured: set DB_URL, or sign in when serving HTTP";

  /**
   * Runs as stdio or the CLI would with DB_URL unset.
   */
  public static class Profile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      return Map.of("db.jdbc.url", "");
    }
  }

  @Inject
  QueryCommand queryCommand;

  @Inject
  IntrospectCommand introspectCommand;

  @Inject
  CommandLine.IFactory factory;

  @Inject
  CapturingOutput output;

  @Inject
  DatabaseMcpTools mcpTools;

  @BeforeEach
  void setUp() {
    output.reset();
  }

  @Test
  void queryCommandFailsWithNoDatabase() {
    int exitCode = new CommandLine(queryCommand, factory).execute("SELECT 1");

    assertThat("Should fail with exit code 1", exitCode, is(1));
    assertThat("Should say there is no database", output.getStderr(),
        is("Query execution failed: " + NO_DATABASE + "\n"));
  }

  @Test
  void introspectCommandFailsWithNoDatabase() {
    int exitCode = new CommandLine(introspectCommand, factory).execute();

    assertThat("Should fail with exit code 1", exitCode, is(1));
    assertThat("Should say there is no database", output.getStderr(),
        is("Introspection failed: " + NO_DATABASE + "\n"));
  }

  @Test
  void executeSqlToolReportsNoDatabase() {
    assertThat("Should say there is no database", mcpTools.executeSql("SELECT 1", 1),
        is("Error: " + NO_DATABASE));
  }

  @Test
  void introspectToolReportsNoDatabase() {
    assertThat("Should say there is no database", mcpTools.introspect(null, null),
        is("Error: " + NO_DATABASE));
  }
}
