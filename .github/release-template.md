## Installation

### Native Binary

**Linux (x64):**

```bash
wget https://github.com/{{REPO}}/releases/download/{{TAG}}/{{ARTIFACT_NAME}}-{{VERSION}}-linux-x64
chmod +x {{ARTIFACT_NAME}}-{{VERSION}}-linux-x64
```

**macOS (Apple Silicon):**

```bash
wget https://github.com/{{REPO}}/releases/download/{{TAG}}/{{ARTIFACT_NAME}}-{{VERSION}}-macos-arm64
chmod +x {{ARTIFACT_NAME}}-{{VERSION}}-macos-arm64
# Remove quarantine attribute (macOS marks downloaded executables as untrusted)
xattr -d com.apple.quarantine {{ARTIFACT_NAME}}-{{VERSION}}-macos-arm64
```

### Bytecode (Java 21+)

```bash
wget https://github.com/{{REPO}}/releases/download/{{TAG}}/{{ARTIFACT_NAME}}-{{VERSION}}.jar
```

## Usage

```bash
BIN=./{{ARTIFACT_NAME}}-{{VERSION}}-linux-x64   # or the macOS binary, or "java -jar {{ARTIFACT_NAME}}-{{VERSION}}.jar"
export DB_URL=jdbc:sqlite:app.db             # plus DB_USERNAME and DB_PASSWORD where needed

$BIN                                         # MCP server over stdio
$BIN introspect [schema [table]]
$BIN query "SELECT 1" [--page n]
```

`serve` runs one MCP server over HTTP that clients share, at `http://127.0.0.1:7432/mcp`. Clients sign in to a database with OAuth, so it does not read `DB_URL`:

```bash
$BIN serve [--port n]
```

## Checksum Verification

Download the corresponding `.sha256` file and verify:
```bash
sha256sum -c {{ARTIFACT_NAME}}-{{VERSION}}-linux-x64.sha256
```
