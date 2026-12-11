package dev.emcc.ecore.persistence;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Where the picture is kept when an admin chooses PostgreSQL (ADR-0068 point 3): the database's
 * host, port, name and user from {@code settings/emcc.properties}, the password from {@code
 * settings/credentials/}, and the schema ECore keeps its tables in. ECore connects only to this
 * host.
 *
 * @param schema the schema of ECore's tables in that database, made if it is missing; lower-case
 *     letters, digits and {@code _}, starting with a letter
 */
public record PostgresSettings(String host, int port, String database, String user, String password, String schema) {

  /** The schema ECore uses unless an admin names another. */
  public static final String DEFAULT_SCHEMA = "emcc";

  private static final Pattern SCHEMA = Pattern.compile("[a-z][a-z0-9_]{0,62}");
  /** A host name, an IPv4 address or an IPv6 address: nothing the JDBC URL would read as more. */
  private static final Pattern HOST = Pattern.compile("[A-Za-z0-9.:-]{1,253}");
  private static final Pattern DATABASE = Pattern.compile("[A-Za-z0-9_.-]{1,63}");

  public PostgresSettings {
    Objects.requireNonNull(host, "host");
    Objects.requireNonNull(database, "database");
    Objects.requireNonNull(user, "user");
    Objects.requireNonNull(password, "password");
    Objects.requireNonNull(schema, "schema");
    if (host.isBlank() || database.isBlank() || user.isBlank()) {
      throw new IllegalArgumentException("the database's host, name and user must be set");
    }
    if (port < 1 || port > 65_535) {
      throw new IllegalArgumentException("the database's port must be 1 to 65535: " + port);
    }
    if (!HOST.matcher(host).matches() || !DATABASE.matcher(database).matches()) {
      // Both go into the JDBC URL: a ? / or ; would add the driver's own parameters.
      throw new IllegalArgumentException("the database's host must be a name or an address, and its name letters, digits, _, . and -");
    }
    if (!SCHEMA.matcher(schema).matches()) {
      // It is written into SQL as a name, so only a plain one is accepted.
      throw new IllegalArgumentException("the schema must be lower-case letters, digits and _, starting with a letter: " + schema);
    }
  }

  /** The JDBC URL, without the user or password. */
  public String url() {
    return "jdbc:postgresql://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + port + "/" + database;
  }

  /** The same database with another schema. */
  public PostgresSettings schema(String other) {
    return new PostgresSettings(host, port, database, user, password, other);
  }

  /** Never shows the password. */
  @Override
  public String toString() {
    return user + "@" + host + ":" + port + "/" + database + " (schema " + schema + ")";
  }
}
