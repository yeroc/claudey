package org.geekden.mcp.database.config;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class JdbcUrlTest {

  @Test
  void masksAPasswordQueryParameter() {
    assertThat("Should hide the password after ?",
        JdbcUrl.masked("jdbc:postgresql://db:5432/app?password=secret&ssl=true"),
        is("jdbc:postgresql://db:5432/app?password=***&ssl=true"));
    assertThat("Should hide the password after &",
        JdbcUrl.masked("jdbc:postgresql://db:5432/app?user=u&password=secret"),
        is("jdbc:postgresql://db:5432/app?user=u&password=***"));
  }

  @Test
  void masksAPasswordPropertyAfterASemicolon() {
    assertThat("Should hide the password between semicolons",
        JdbcUrl.masked("jdbc:sqlserver://db;user=u;password=secret;encrypt=true"),
        is("jdbc:sqlserver://db;user=u;password=***;encrypt=true"));
  }

  @Test
  void masksAPasswordParameterWhateverItsCase() {
    assertThat("Should hide the password named in capitals",
        JdbcUrl.masked("jdbc:postgresql://db/app?PassWord=secret"),
        is("jdbc:postgresql://db/app?PassWord=***"));
  }

  @Test
  void masksThePasswordInUserInformation() {
    assertThat("Should hide the password before the host",
        JdbcUrl.masked("jdbc:mysql://u:secret@db:3306/app"),
        is("jdbc:mysql://u:***@db:3306/app"));
  }

  @Test
  void leavesParametersThatOnlyContainTheWordPassword() {
    String url = "jdbc:postgresql://db/app?passwordless=true&user_password=x";

    assertThat("Should leave parameters not named password", JdbcUrl.masked(url), is(url));
  }

  @Test
  void leavesAnAtSignAfterThePortAlone() {
    String url = "jdbc:postgresql://db:5432/app?application_name=me@laptop";

    assertThat("Should not take host:port for user information", JdbcUrl.masked(url), is(url));
  }

  @Test
  void leavesAUrlWithoutAPasswordUnchanged() {
    assertThat("Should leave a URL without secrets",
        JdbcUrl.masked("jdbc:sqlite:target/app.db"), is("jdbc:sqlite:target/app.db"));
  }
}
