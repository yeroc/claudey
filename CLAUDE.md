# CLAUDE.md

## Code Style

- Always use 2 space indents, no tabs

## Testing

- Assert with Hamcrest `assertThat()` only. JUnit assertions (`assertEquals`, `assertTrue`, `assertNull`, etc.) are banned.
- JUnit `assertThrows` is allowed; assert on the exception it returns with `assertThat`:

  ```java
  IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parse(""));
  assertThat("Should explain the problem", e.getMessage(), containsString("empty"));
  ```

- Capture stdout/stderr with system-stubs called programmatically (`SystemStubs.tapSystemErr(...)`), not its JUnit extension, which conflicts with `@QuarkusTest`.

## CI and Releases

- CI runs only when dispatched by hand: run `ci.yml` on the branch before merging.
- Release a module by pushing a `<module>-<version>` tag, e.g. `database-1.1.0`. Use `-beta-N` versions (e.g. `database-1.1.0-beta-1`) for pre-releases.
