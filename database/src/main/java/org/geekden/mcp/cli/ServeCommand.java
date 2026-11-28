package org.geekden.mcp.cli;

import io.quarkus.runtime.Quarkus;
import org.jboss.logging.Logger;
import picocli.CommandLine;

/**
 * Serve command: runs the MCP server over Streamable HTTP.
 * <p>
 * The HTTP listener itself is enabled before Quarkus starts (see
 * {@code Main#main}); this command only keeps the application running.
 *
 * Usage:
 *   serve                         # MCP server on HTTP (default port 8080, path /mcp)
 */
@CommandLine.Command(
  name = "serve",
  description = "Run the MCP server over Streamable HTTP",
  mixinStandardHelpOptions = true
)
public class ServeCommand implements Runnable {

  private static final Logger LOG = Logger.getLogger(ServeCommand.class);

  @Override
  public void run() {
    LOG.info("MCP (HTTP) server ready.");
    Quarkus.waitForExit();
  }
}
