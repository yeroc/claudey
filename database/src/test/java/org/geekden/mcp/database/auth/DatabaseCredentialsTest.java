package org.geekden.mcp.database.auth;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class DatabaseCredentialsTest {

  @Test
  void textHidesThePasswordAndAnyPasswordInTheUrl() {
    DatabaseCredentials credentials = new DatabaseCredentials(
        "jdbc:postgresql://db/app?password=in-url", "corey", "entered");

    assertThat("Should show the URL masked and the username, without either password",
        credentials.toString(),
        is("DatabaseCredentials[url=jdbc:postgresql://db/app?password=***, username=corey]"));
  }
}
