package org.geekden.oauth;

import io.vertx.ext.web.RoutingContext;

/**
 * The scheme and authority a request was addressed to, from which absolute URLs in metadata and
 * challenges are built. Behind a proxy, the router's forwarded-header handling decides what the
 * request reports.
 */
final class BaseUrl {

  private BaseUrl() {
  }

  static String of(RoutingContext context) {
    return context.request().scheme() + "://" + context.request().authority();
  }
}
