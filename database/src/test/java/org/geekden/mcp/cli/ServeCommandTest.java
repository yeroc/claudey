package org.geekden.mcp.cli;

import io.quarkus.runtime.QuarkusBindException;
import org.geekden.mcp.database.auth.SealKey;
import org.junit.jupiter.api.Test;

import java.net.BindException;
import java.util.OptionalInt;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static uk.org.webcompere.systemstubs.SystemStubs.tapSystemErr;

/**
 * Tests for the launch decision made before Quarkus starts: whether the
 * command line serves HTTP, and on which port.
 */
class ServeCommandTest {

  @Test
  void testServeListensOnDefaultPort() {
    assertThat("serve should listen on the default port",
        ServeCommand.listenPort("serve"), is(OptionalInt.of(7432)));
  }

  @Test
  void testPortOptionOverridesDefault() {
    assertThat("--port should choose the listening port",
        ServeCommand.listenPort("serve", "--port", "9000"), is(OptionalInt.of(9000)));
    assertThat("--port=N form should choose the listening port",
        ServeCommand.listenPort("serve", "--port=9001"), is(OptionalInt.of(9001)));
  }

  @Test
  void testStdioModeDoesNotListen() {
    assertThat("No arguments (stdio mode) should not enable the HTTP listener",
        ServeCommand.listenPort(), is(OptionalInt.empty()));
  }

  @Test
  void testCliCommandsDoNotListen() {
    assertThat("introspect should not enable the HTTP listener",
        ServeCommand.listenPort("introspect"), is(OptionalInt.empty()));
    assertThat("query should not enable the HTTP listener",
        ServeCommand.listenPort("query", "serve"), is(OptionalInt.empty()));
  }

  @Test
  void testHelpDoesNotListen() {
    assertThat("serve --help should only print help",
        ServeCommand.listenPort("serve", "--help"), is(OptionalInt.empty()));
    assertThat("serve --version should only print the version",
        ServeCommand.listenPort("serve", "--version"), is(OptionalInt.empty()));
  }

  @Test
  void testInvalidArgumentsDoNotListen() {
    // Picocli reports the usage error once Quarkus has booted
    assertThat("Non-numeric port should not enable the HTTP listener",
        ServeCommand.listenPort("serve", "--port", "abc"), is(OptionalInt.empty()));
    assertThat("Unknown option should not enable the HTTP listener",
        ServeCommand.listenPort("serve", "--bogus"), is(OptionalInt.empty()));
  }

  @Test
  void testPortOutsideTcpRangeDoesNotListen() {
    // Quarkus would treat 0 as "pick a random port", which clients cannot find
    assertThat("Port 0 should not enable the HTTP listener",
        ServeCommand.listenPort("serve", "--port", "0"), is(OptionalInt.empty()));
    assertThat("Negative port should not enable the HTTP listener",
        ServeCommand.listenPort("serve", "--port", "-1"), is(OptionalInt.empty()));
    assertThat("Port above 65535 should not enable the HTTP listener",
        ServeCommand.listenPort("serve", "--port", "65536"), is(OptionalInt.empty()));
  }

  @Test
  void testPortsAtTheEdgesOfTcpRangeListen() {
    assertThat("Port 1 should be accepted",
        ServeCommand.listenPort("serve", "--port", "1"), is(OptionalInt.of(1)));
    assertThat("Port 65535 should be accepted",
        ServeCommand.listenPort("serve", "--port", "65535"), is(OptionalInt.of(65535)));
  }

  // Tests for reporting a startup failure

  @Test
  void testPortInUseIsReportedWithRemedy() throws Exception {
    // Quarkus wraps the listener's BindException like this when the port is taken
    Throwable failure = new RuntimeException("Unable to start HTTP server",
        new QuarkusBindException("127.0.0.1", 7432, new BindException("Address already in use")));

    String stderr = tapSystemErr(() -> ServeCommand.reportStartupFailure(failure));

    assertThat("Should name the port and suggest --port",
        stderr, is("Error: port 7432 is already in use on 127.0.0.1. "
            + "Choose another port with: serve --port <port>" + System.lineSeparator()));
  }

  @Test
  void testInvalidSealKeyIsReported() throws Exception {
    // Quarkus wraps a failure to create a bean while starting like this
    Throwable failure = new RuntimeException("Failed to start quarkus",
        new SealKey.InvalidSealKeyException("MCP_SEAL_KEY must be a base64-encoded 32-byte key",
            new IllegalArgumentException("Illegal base64 character 21")));

    String stderr = tapSystemErr(() -> ServeCommand.reportStartupFailure(failure));

    assertThat("Should say what MCP_SEAL_KEY must be",
        stderr, is("Error: MCP_SEAL_KEY must be a base64-encoded 32-byte key" + System.lineSeparator()));
  }

  @Test
  void testOtherFailuresAreLeftToQuarkus() throws Exception {
    String stderr = tapSystemErr(() ->
        ServeCommand.reportStartupFailure(new IllegalStateException("boom")));

    assertThat("Should not add anything for other failures", stderr, is(emptyString()));
  }

  @Test
  void testNormalExitIsSilent() throws Exception {
    String stderr = tapSystemErr(() -> ServeCommand.reportStartupFailure(null));

    assertThat("Should not print anything without a failure", stderr, is(emptyString()));
  }
}
