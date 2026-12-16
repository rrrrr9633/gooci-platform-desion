package io.dsh.runtime.persistence;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** Trusted host material only. Never serialize or return from an API. */
public final class PgCredentials {
    private final String host, database, username, password, sslMode;
    private final int port;
    public PgCredentials(String host, int port, String database, String username, String password, String sslMode) {
        if (host == null || !host.matches("[a-zA-Z0-9.-]{1,253}") || port < 1 || port > 65535
                || database == null || !database.matches("[a-zA-Z0-9_]{1,63}") || username == null || username.isBlank()
                || password == null || password.isEmpty() || !java.util.Set.of("disable", "require", "verify-full").contains(sslMode))
            throw DataRules.invalid("Invalid PostgreSQL endpoint");
        this.host=host; this.port=port; this.database=database; this.username=username; this.password=password; this.sslMode=sslMode;
    }
    public String url() { return "jdbc:postgresql://" + host + ":" + port + "/" + database; }
    public String username() { return username; }
    public Properties properties() {
        var p = new Properties();
        p.setProperty("user", username); p.setProperty("password", password); p.setProperty("sslmode", sslMode);
        p.setProperty("stringtype", "unspecified"); p.setProperty("connectTimeout", "3");
        p.setProperty("socketTimeout", "6"); p.setProperty("ApplicationName", "dsh-app-runtime-data");
        return p;
    }
    public Connection connect() throws SQLException { return DriverManager.getConnection(url(), properties()); }
    String host() { return host; }
    int port() { return port; }
    String database() { return database; }
    String sslMode() { return sslMode; }
    String password() { return password; }
    @Override public String toString() { return "PgCredentials[redacted]"; }
}
