package org.geekden.mcp.cli;

import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.http.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import uk.org.webcompere.systemstubs.properties.SystemProperties;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.ServerSocketChannel;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static uk.org.webcompere.systemstubs.SystemStubs.restoreSystemProperties;

class InheritedSocketTransportTest {

  @AfterEach
  void forgetInheritedSocket() {
    InheritedSocketTransport.inherited = null;
  }

  @Test
  void httpIsServedOnTheInheritedSocket() throws Exception {
    try (ServerSocketChannel listening = ServerSocketChannel.open()) {
      listening.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
      int port = ((InetSocketAddress) listening.getLocalAddress()).getPort();

      restoreSystemProperties(() -> {
        InheritedSocketTransport.inherit(listening);

        assertThat("Listener should report the inherited socket's host",
            System.getProperty("quarkus.http.host"), is("127.0.0.1"));
        assertThat("Listener should report the inherited socket's port",
            System.getProperty("quarkus.http.port"), is(String.valueOf(port)));
      });

      // As Quarkus starts Vert.x once prefer-native-transport is set, with its DNS resolver off
      Vertx vertx = new SystemProperties("vertx.disableDnsResolver", "true")
          .execute(() -> Vertx.vertx(new VertxOptions().setPreferNativeTransport(true)));
      try {
        HttpServer server = vertx.createHttpServer()
            .requestHandler(request -> request.response().end("served"))
            .listen(port, "127.0.0.1")
            .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);

        HttpResponse<String> response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/")).build(),
            HttpResponse.BodyHandlers.ofString());

        assertThat("Should be served by the server listening on the inherited socket",
            response.body(), is("served"));
        assertThat("Server should be on the inherited socket's port", server.actualPort(), is(port));
      } finally {
        vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
      }
    }
  }

  @Test
  void socketNotOnLoopbackIsRefused() throws Exception {
    InetSocketAddress everyInterface = new InetSocketAddress(InetAddress.getByName("0.0.0.0"), 7432);

    IllegalStateException refused = assertThrows(IllegalStateException.class,
        () -> InheritedSocketTransport.requireLoopback(everyInterface));
    assertThat("Should say which address was refused and why", refused.getMessage(),
        is("The socket passed on stdin listens on 0.0.0.0:7432; the server listens only on loopback, "
            + "such as 127.0.0.1:7432"));
  }
}
