package org.geekden.mcp.database.config;

import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Database configuration using MicroProfile Config.
 * <p>
 * Holds how query results are presented. The database to connect to comes from
 * {@link org.geekden.mcp.database.provider.ConnectionProvider#credentials()}.
 */
@ApplicationScoped
@RegisterForReflection
public class DatabaseConfig {

  @ConfigProperty(name = "db.page-size", defaultValue = "100")
  int pageSize;

  public int getPageSize() {
    return pageSize;
  }
}
