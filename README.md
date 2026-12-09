# MCP Database Server

[![CI](https://github.com/yeroc/claudey/actions/workflows/ci.yml/badge.svg)](https://github.com/yeroc/claudey/actions/workflows/ci.yml)

A Model Context Protocol (MCP) server for database introspection and SQL execution, built with Quarkus.

## Features

- 🔍 **Database Introspection** - Browse schemas, tables, and column metadata
- 🚀 **SQL Execution** - Execute queries with automatic pagination
- 📊 **Multiple Databases** - PostgreSQL, SQLite support
- ⚡ **Native Binary** - Fast startup times with GraalVM native compilation
- 🎯 **CLI Mode** - Command-line interface for testing and one-shot queries
- 🔌 **MCP Compatible** - Works with any MCP-compatible client

## Quick Start

### Prerequisites

- Java 21+ (for JVM mode)
- GraalVM 25 (for native compilation)
- PostgreSQL or SQLite database

### Installation

#### JVM Mode

```bash
# Build the project
mvn clean package

# Run the server
java -jar database/target/mcp-database-server-*.jar
```

#### Native Mode

```bash
# Build native binary
mvn -pl database -am package -Dnative

# Run native binary
./database/target/mcp-database-server-HEAD-SNAPSHOT
```

## Configuration

Configure database connection via environment variables:

```bash
export DB_URL="jdbc:postgresql://localhost:5432/mydb"
export DB_USERNAME="myuser"
export DB_PASSWORD="mypassword"
export DB_PAGE_SIZE="100"  # Optional, default: 100
```

### Supported Databases

- **PostgreSQL** - `jdbc:postgresql://host:port/database`
- **SQLite** - `jdbc:sqlite:/path/to/database.db`

## Usage

### MCP Mode (stdio)

Run the server in MCP mode to interact with MCP clients:

```bash
java -jar database/target/mcp-database-server-*.jar
```

### MCP Mode (HTTP daemon)

`serve` runs one long-lived server that any number of MCP clients share. Clients sign in with OAuth: the browser shows a form for the JDBC URL, username and password, the server checks them by connecting, and the credentials are sealed (AES-GCM) inside the OAuth tokens. Clients only ever hold opaque tokens, so agents never see database credentials, and the server keeps no state. `DB_URL`, `DB_USERNAME` and `DB_PASSWORD` are not used in this mode.

```bash
java -jar database/target/mcp-database-server-*.jar serve              # http://127.0.0.1:7432/mcp
java -jar database/target/mcp-database-server-*.jar serve --port 8123
```

The server listens on `127.0.0.1` only.

Register it with Claude Code, then run `/mcp`, pick the server and choose **Authenticate**:

```bash
claude mcp add --transport http orders-db http://127.0.0.1:7432/mcp
```

- **One registration per database.** Add the same URL again under another name (for example `claude mcp add --transport http analytics-db http://127.0.0.1:7432/mcp`) and sign in to that one with different credentials. Each registration keeps its own tokens and gets its own tools.
- **Restarting the server signs everyone out.** Tokens are sealed with a key generated at startup, so a restart invalidates them all. Clients are asked to sign in again; `/mcp` → **Authenticate** goes straight to the form. To keep sign-ins across restarts, set `MCP_SEAL_KEY` to a base64-encoded 32-byte key (e.g. `openssl rand -base64 32`).
- **Your browser can remember the form.** Its password manager can save and fill the JDBC URL, username and password.

#### Starting on demand with systemd

systemd can hold the port and start the server on the first connection. It hands the listening socket over on stdin, and the server serves on that socket instead of `--port`.

`~/.config/systemd/user/mcp-database.socket`:

```ini
[Socket]
ListenStream=127.0.0.1:7432

[Install]
WantedBy=sockets.target
```

`~/.config/systemd/user/mcp-database.service`:

```ini
[Service]
ExecStart=%h/bin/mcp-database-server serve
StandardInput=socket
# MCP_SEAL_KEY=<openssl rand -base64 32>, so restarts keep sign-ins
EnvironmentFile=%h/.config/mcp-database/env
```

```bash
systemctl --user daemon-reload
systemctl --user enable --now mcp-database.socket
```

The socket must listen on loopback: `ListenStream=7432` alone listens on every interface, and the server refuses it.

### CLI Mode

Execute commands directly from the command line:

```bash
# Show usage
./database/target/mcp-database-server-HEAD-SNAPSHOT --help

# Introspect all schemas
./database/target/mcp-database-server-HEAD-SNAPSHOT introspect

# Introspect specific schema
./database/target/mcp-database-server-HEAD-SNAPSHOT introspect public

# Introspect specific table
./database/target/mcp-database-server-HEAD-SNAPSHOT introspect public users

# Execute SQL query
./database/target/mcp-database-server-HEAD-SNAPSHOT query "SELECT * FROM users"

# Execute SQL query with pagination
./database/target/mcp-database-server-HEAD-SNAPSHOT query "SELECT * FROM users" --page 2
```

## MCP Tools

### introspect

Browse database schemas and table structures.

**Parameters:**
- `schema` (optional) - Schema name to introspect
- `table` (optional) - Table name to describe (requires schema)

**Examples:**
```json
// List all schemas
{ "name": "introspect" }

// List tables in schema
{ "name": "introspect", "arguments": { "schema": "public" } }

// Describe table structure
{ "name": "introspect", "arguments": { "schema": "public", "table": "users" } }
```

### executeSql

Execute SQL queries with automatic pagination.

**Parameters:**
- `query` (required) - SQL query to execute
- `page` (optional) - Page number (default: 1)

**Examples:**
```json
// Execute SELECT query
{ "name": "executeSql", "arguments": { "query": "SELECT * FROM users" } }

// Execute with pagination
{ "name": "executeSql", "arguments": { "query": "SELECT * FROM users", "page": 2 } }

// Execute INSERT
{ "name": "executeSql", "arguments": { "query": "INSERT INTO users (name) VALUES ('Alice')" } }
```

## Development

See [DEVELOPMENT.md](docs/DEVELOPMENT.md) for development setup, build instructions, and CI/CD documentation.

### Building

```bash
# Compile
mvn clean compile

# Run tests
mvn test

# Package (JVM)
mvn clean package

# Package (Native)
mvn package -Dnative
```

### Testing

```bash
# Run all tests
mvn test

# Run with PostgreSQL
export DB_URL="jdbc:postgresql://localhost:5432/testdb"
export DB_USERNAME="testuser"
export DB_PASSWORD="testpass"
mvn test
```

## Architecture

- **Framework**: Quarkus 3.40.x LTS
- **Java Version**: 21
- **MCP Extension**: Quarkiverse MCP Server (stdio and HTTP)
- **Connection Pooling**: HikariCP
- **Configuration**: MicroProfile Config
- **Testing**: JUnit 5

## Contributing

Contributions are welcome! Please see [DEVELOPMENT.md](docs/DEVELOPMENT.md) for guidelines.

## License

[Add license information here]

## Links

- [Model Context Protocol Specification](https://modelcontextprotocol.io/)
- [Quarkus Documentation](https://quarkus.io/guides/)
- [Quarkiverse MCP Extension](https://github.com/quarkiverse/quarkus-mcp-server)
