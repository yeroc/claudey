package org.geekden.oauth;

import java.util.Map;

/**
 * What a successful sign-in grants: the credential an access token carries, the credential a
 * refresh token carries, and how long the access token may be used.
 */
public record Grant(Map<String, Object> access, Map<String, Object> refresh, long expiresIn) {
}
