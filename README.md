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
- GraalVM 21+ (for native compilation)
- PostgreSQL or SQLite database

### Installation

#### JVM Mode

```bash
# Build the project
mvn clean package

# Run the server
java -jar target/quarkus-app/quarkus-run.jar
```

#### Native Mode

```bash
# Build native binary
mvn package -Dnative

# Run native binary
./target/test-app-1.0-SNAPSHOT-runner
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
- **SQLite** - `jdbc:sqlite:/path/to/database.db` or `jdbc:sqlite::memory:`

## Usage

### MCP Mode (stdio)

Run the server in MCP mode to interact with MCP clients:

```bash
java -jar target/quarkus-app/quarkus-run.jar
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

### CLI Mode

Execute commands directly from the command line:

```bash
# Show usage
./target/test-app-1.0-SNAPSHOT-runner --cli

# Introspect all schemas
./target/test-app-1.0-SNAPSHOT-runner --cli introspect

# Introspect specific schema
./target/test-app-1.0-SNAPSHOT-runner --cli introspect public

# Introspect specific table
./target/test-app-1.0-SNAPSHOT-runner --cli introspect public users

# Execute SQL query
./target/test-app-1.0-SNAPSHOT-runner --cli query "SELECT * FROM users"

# Execute SQL query with pagination
./target/test-app-1.0-SNAPSHOT-runner --cli query "SELECT * FROM users" --page 2
```

## MCP Tools

### introspect

Browse database schemas and table structures.

**Parameters:**
- `schema` (optional) - Schema name to introspect
- `table` (optional) - Table name to describe (requires schema)

**Examples:**
```json
// List all schemas and tables
{ "name": "introspect" }

// List tables in schema
{ "name": "introspect", "arguments": { "schema": "public" } }

// Describe table structure
{ "name": "introspect", "arguments": { "schema": "public", "table": "users" } }
```

### execute_sql

Execute SQL queries with automatic pagination.

**Parameters:**
- `query` (required) - SQL query to execute
- `page` (optional) - Page number (default: 1)

**Examples:**
```json
// Execute SELECT query
{ "name": "execute_sql", "arguments": { "query": "SELECT * FROM users" } }

// Execute with pagination
{ "name": "execute_sql", "arguments": { "query": "SELECT * FROM users", "page": 2 } }

// Execute INSERT
{ "name": "execute_sql", "arguments": { "query": "INSERT INTO users (name) VALUES ('Alice')" } }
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

# Run with SQLite
export DB_URL="jdbc:sqlite::memory:"
mvn test
```

## Project Status

**Current Phase**: Phase 2 - CI/CD & Release Pipeline

See [Implementation Phases](docs/implementation-phases.md) for detailed roadmap.

### ✅ Completed
- Phase 1: Foundation & Project Setup (JVM mode)
- Phase 2: CI/CD & Release Pipeline

### 🚧 In Progress
- Phase 1: Native compilation testing

### 📋 Planned
- Phase 3: Database Introspection Tool
- Phase 4: SQL Execution Tool
- Phase 5: Error Handling & Robustness
- Phase 6: Integration Testing & Documentation
- Phase 7: Performance Optimization (Optional)

## Architecture

- **Framework**: Quarkus 3.27.0 LTS
- **Java Version**: 21
- **MCP Extension**: Quarkiverse MCP Server stdio 1.7.0
- **Connection Pooling**: Agroal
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
