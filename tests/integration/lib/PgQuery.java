import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.Properties;

/**
 * The ITA's SQL helper for the picture store's specs (lib/postgres.mjs): runs one statement against the
 * ESA's PostgreSQL with the JDBC driver taken from the server jar, run with the JDK's single-file launcher.
 * Arguments: the JDBC URL, the user, the statement. The password comes in the environment variable
 * EMC2_ITA_PG_PASSWORD, never on the command line. Prints each row's columns separated by tabs, one row
 * a line; for a statement without rows, nothing.
 */
public class PgQuery {
  public static void main(String[] args) throws Exception {
    if (args.length != 3) {
      throw new IllegalArgumentException("usage: PgQuery <jdbc url> <user> <statement>");
    }
    Properties props = new Properties();
    props.setProperty("user", args[1]);
    props.setProperty("password", System.getenv("EMC2_ITA_PG_PASSWORD"));
    try (Connection c = DriverManager.getConnection(args[0], props); Statement s = c.createStatement()) {
      if (s.execute(args[2])) {
        try (ResultSet r = s.getResultSet()) {
          ResultSetMetaData m = r.getMetaData();
          StringBuilder out = new StringBuilder();
          while (r.next()) {
            for (int i = 1; i <= m.getColumnCount(); i++) {
              if (i > 1) out.append('\t');
              out.append(r.getString(i));
            }
            out.append('\n');
          }
          System.out.print(out);
        }
      }
    }
  }
}
