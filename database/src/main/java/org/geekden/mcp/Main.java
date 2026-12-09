package org.geekden.mcp;

import io.quarkiverse.mcp.server.stdio.runtime.StdioMcpMessageHandler;
import io.quarkus.runtime.ApplicationLifecycleManager;
import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.geekden.mcp.cli.InheritedSocketTransport;
import org.geekden.mcp.cli.IntrospectCommand;
import org.geekden.mcp.cli.QueryCommand;
import org.geekden.mcp.cli.ServeCommand;
import org.jboss.logging.Logger;
import picocli.CommandLine;

import java.util.function.BiConsumer;

/**
 * MCP Database Server
 *
 * - No arguments: Runs as stdio MCP server for AI agents (default)
 * - CLI subcommands: One-shot database commands for testing
 *
 * Usage:
 *   ./app                         # MCP server mode
 *   ./app serve                   # MCP server over Streamable HTTP (127.0.0.1:7432)
 *   ./app serve --port 9000       # ... on another port
 *   ./app introspect              # CLI: List schemas/tables
 *   ./app introspect public       # CLI: List tables in schema
 *   ./app introspect public users # CLI: Show table structure
 *   ./app query "SELECT * FROM t" # CLI: Execute query
 *   ./app query "..." --page 2    # CLI: Execute with pagination
 *   ./app --help                  # Show help
 */
@QuarkusMain
@CommandLine.Command(
  mixinStandardHelpOptions = true,
  versionProvider = AppVersionProvider.class,
  description = "MCP Database Server - runs as stdio server by default, or use CLI subcommands",
  subcommands = { IntrospectCommand.class, QueryCommand.class, ServeCommand.class }
)
public class Main implements Runnable, QuarkusApplication {

  static {
    // Set LogManager before any JUL access (must be in static block)
    System.setProperty("java.util.logging.manager", "org.jboss.logmanager.LogManager");
  }

  private static final Logger LOG = Logger.getLogger(Main.class);

  /**
   * Process entry point.
   * <p>
   * The HTTP listener is off by default (quarkus.http.host-enabled=false) so
   * stdio and CLI modes open no port. It is runtime configuration read while
   * Quarkus boots, so it must be decided here, before Picocli parses arguments.
   */
  public static void main(String... args) {
    ServeCommand.listenPort(args).ifPresent(port -> {
      System.setProperty("quarkus.http.host-enabled", "true");
      System.setProperty("quarkus.http.port", String.valueOf(port));
      try {
        InheritedSocketTransport.inheritListeningSocket();
      } catch (IllegalStateException e) {
        System.err.println("Error: " + e.getMessage());
        System.exit(1);
      }
      // The stdio extension defaults the MCP connection idle timeout to never, since its
      // single session lives as long as the process. HTTP sessions are abandoned by
      // clients that go away, so restore the MCP extension's own default for them.
      System.setProperty("quarkus.mcp.server.connection-idle-timeout", "30m");

      BiConsumer<Integer, Throwable> quarkusExit = ApplicationLifecycleManager.getDefaultExitCodeHandler();
      ApplicationLifecycleManager.setDefaultExitCodeHandler((exitCode, failure) -> {
        ServeCommand.reportStartupFailure(failure);
        quarkusExit.accept(exitCode, failure);
      });
    });
    Quarkus.run(Main.class, args);
  }

  @Inject
  CommandLine.IFactory factory;

  @Inject
  StdioMcpMessageHandler mcpHandler;

  @ConfigProperty(name = "quarkus.application.name")
  String appName;

  /**
   * Called by Picocli when no subcommand is specified.
   * Starts the MCP stdio server.
   */
  @Override
  public void run() {
    LOG.info("Initializing MCP (stdio) server...");

    mcpHandler.initialize(System.out);

    LOG.info("MCP (stdio) server ready.");

    // Keep the application running for MCP server mode
    Quarkus.waitForExit();
  }

  /**
   * QuarkusApplication entry point.
   * Creates CommandLine and delegates to Picocli for execution.
   */
  @Override
  public int run(String... args) throws Exception {
    return new CommandLine(this, factory).setCommandName(appName).execute(args);
  }
}
