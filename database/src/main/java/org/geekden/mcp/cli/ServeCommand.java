package org.geekden.mcp.cli;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.QuarkusBindException;
import io.quarkus.runtime.util.ExceptionUtil;
import org.geekden.mcp.database.auth.SealKey;
import org.jboss.logging.Logger;
import picocli.CommandLine;

import java.util.Arrays;
import java.util.OptionalInt;

/**
 * Serve command: runs the MCP server over Streamable HTTP on localhost.
 * <p>
 * The HTTP listener itself is configured before Quarkus starts (see
 * {@link #listenPort(String...)} and {@code Main#main}); this command only
 * keeps the application running.
 *
 * Usage:
 *   serve                         # MCP server on http://127.0.0.1:7432/mcp
 *   serve --port 9000             # MCP server on http://127.0.0.1:9000/mcp
 */
@CommandLine.Command(
  name = ServeCommand.NAME,
  description = "Run the MCP server over Streamable HTTP on localhost",
  mixinStandardHelpOptions = true
)
public class ServeCommand implements Runnable {

  static final String NAME = "serve";

  private static final Logger LOG = Logger.getLogger(ServeCommand.class);

  @CommandLine.Option(
    names = {"--port"},
    description = "Port to listen on (default: ${DEFAULT-VALUE})",
    defaultValue = "7432",
    converter = TcpPort.class
  )
  int port;

  /**
   * Accepts only ports a client can connect to. Quarkus would treat 0 as
   * "listen on a random port", which no client could find.
   */
  static class TcpPort implements CommandLine.ITypeConverter<Integer> {

    private static final int MIN = 1;
    private static final int MAX = 65535;

    @Override
    public Integer convert(String value) {
      int port;
      try {
        port = Integer.parseInt(value);
      } catch (NumberFormatException e) {
        throw new CommandLine.TypeConversionException("'" + value + "' is not a port number");
      }
      if (port < MIN || port > MAX) {
        throw new CommandLine.TypeConversionException(port + " is not between " + MIN + " and " + MAX);
      }
      return port;
    }
  }

  @Override
  public void run() {
    LOG.info("MCP (HTTP) server ready.");
    Quarkus.waitForExit();
  }

  /**
   * The port a command line asks the HTTP listener to use, or empty if the
   * command line does not run the HTTP server.
   * <p>
   * Runs before Quarkus boots, because the listener is runtime configuration
   * read during boot, while Picocli normally parses only after boot.
   */
  public static OptionalInt listenPort(String... args) {
    if (args.length == 0 || !NAME.equals(args[0])) {
      return OptionalInt.empty();
    }

    ServeCommand command = new ServeCommand();
    try {
      CommandLine.ParseResult result = new CommandLine(command)
          .parseArgs(Arrays.copyOfRange(args, 1, args.length));
      if (result.isUsageHelpRequested() || result.isVersionHelpRequested()) {
        return OptionalInt.empty();
      }
    } catch (CommandLine.ParameterException e) {
      // Picocli reports the usage error once Quarkus has booted
      return OptionalInt.empty();
    }
    return OptionalInt.of(command.port);
  }

  /**
   * Explain on stderr why the server could not start, when the user can fix it.
   * <p>
   * Quarkus logs startup failures, but in this application logs go only to a
   * file, so a busy port or an invalid MCP_SEAL_KEY would otherwise exit silently.
   *
   * @param failure why the application stopped, or null on a normal exit
   */
  public static void reportStartupFailure(Throwable failure) {
    if (failure == null) {
      return;
    }
    if (ExceptionUtil.getRootCause(failure) instanceof QuarkusBindException bind) {
      System.err.println("Error: port " + bind.getPort() + " is already in use on " + bind.getHost() + ". "
          + "Choose another port with: " + NAME + " --port <port>");
      return;
    }
    // The invalid key is not the root cause: it carries the decoding error that made it invalid
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof SealKey.InvalidSealKeyException invalidKey) {
        System.err.println("Error: " + invalidKey.getMessage());
        return;
      }
    }
  }
}
