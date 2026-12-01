package org.geekden.mcp.database.config;

import java.util.regex.Pattern;

/**
 * JDBC URLs as they may be logged.
 */
public final class JdbcUrl {

  /** The password of user information, as in {@code ://user:password@host}. */
  private static final Pattern USER_INFO_PASSWORD = Pattern.compile("(://[^:/@]*):[^@/]*@");

  /** A parameter named password, as in {@code ?password=}, {@code &password=} or {@code ;password=}. */
  private static final Pattern PASSWORD_PARAMETER =
      Pattern.compile("([?&;]password=)[^&;]*", Pattern.CASE_INSENSITIVE);

  private JdbcUrl() {
  }

  /**
   * The URL with any password it carries replaced by {@code ***}.
   */
  public static String masked(String url) {
    String userInfoMasked = USER_INFO_PASSWORD.matcher(url).replaceAll("$1:***@");
    return PASSWORD_PARAMETER.matcher(userInfoMasked).replaceAll("$1***");
  }
}
