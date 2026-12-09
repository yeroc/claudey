package org.geekden.mcp.cli;

import io.netty.channel.ChannelFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.quarkus.runtime.annotations.RegisterForReflection;
import io.vertx.core.impl.transports.JDKTransport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.channels.Channel;
import java.nio.channels.ServerSocketChannel;

/**
 * Vert.x transport that serves HTTP on a listening socket inherited from the
 * parent process on fd 0, as systemd passes one with StandardInput=socket.
 * <p>
 * Vert.x looks this class up with ServiceLoader, but only when
 * quarkus.vertx.prefer-native-transport is true, and uses it only while
 * {@link #isAvailable()}; otherwise it falls back to its own transports.
 * Extending JDKTransport keeps Vert.x treating it as the plain NIO transport.
 * <p>
 * Quarkus native images do not register services automatically: this class
 * is registered for reflection, and its service file is included as a resource
 * (see quarkus.native.resources.includes).
 */
@RegisterForReflection
public class InheritedSocketTransport extends JDKTransport {

  static volatile ServerSocketChannel inherited;

  /**
   * If the parent process passed a listening TCP socket on fd 0, serve HTTP on
   * it instead of binding one, and report its address as the HTTP listener's.
   * Must run before Quarkus boots.
   *
   * @throws IllegalStateException if the socket does not listen on loopback
   */
  public static void inheritListeningSocket() {
    Channel channel;
    try {
      channel = System.inheritedChannel();
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read the socket inherited on fd 0", e);
    }
    inherit(channel);
  }

  static void inherit(Channel channel) {
    if (!(channel instanceof ServerSocketChannel listening)) {
      return;
    }
    InetSocketAddress address;
    try {
      address = (InetSocketAddress) listening.getLocalAddress();
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read the address of the socket inherited on fd 0", e);
    }
    requireLoopback(address);
    inherited = listening;
    System.setProperty("quarkus.vertx.prefer-native-transport", "true");
    System.setProperty("quarkus.http.host", address.getAddress().getHostAddress());
    System.setProperty("quarkus.http.port", String.valueOf(address.getPort()));
  }

  /**
   * The server is reachable only from this machine, as when it binds its own
   * socket on 127.0.0.1.
   */
  static void requireLoopback(InetSocketAddress address) {
    if (!address.getAddress().isLoopbackAddress()) {
      throw new IllegalStateException("The socket passed on stdin listens on "
          + address.getAddress().getHostAddress() + ":" + address.getPort()
          + "; the server listens only on loopback, such as 127.0.0.1:" + address.getPort());
    }
  }

  @Override
  public boolean isAvailable() {
    return inherited != null;
  }

  @Override
  public ChannelFactory<? extends ServerChannel> serverChannelFactory(boolean domainSocket) {
    ServerSocketChannel channel = inherited;
    if (domainSocket || channel == null) {
      return super.serverChannelFactory(domainSocket);
    }
    // Only one server can own the socket: later servers bind their own as usual
    return () -> {
      inherited = null;
      return new BoundServerSocketChannel(channel);
    };
  }

  /** Netty server channel around a socket that is already bound and listening. */
  private static class BoundServerSocketChannel extends NioServerSocketChannel {

    BoundServerSocketChannel(ServerSocketChannel channel) {
      super(channel);
    }

    @Override
    protected void doBind(SocketAddress localAddress) {
      // Already bound by the parent process
    }
  }
}
