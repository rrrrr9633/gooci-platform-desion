package com.gooci.console.config;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** The workbench requires a live PostgreSQL 15+ connection to its own schema before serving traffic. */
@Configuration(proxyBeanMethods = false)
public class PostgreSqlOnly {
    private static final String DRIVER = "org.postgresql.Driver";

    @Bean(destroyMethod = "close")
    HikariDataSource dataSource(Environment environment) throws SQLException {
        Binder binder = Binder.get(environment);
        String url = binder.bind("spring.datasource.url", String.class).orElse("");
        String driver = binder.bind("spring.datasource.driver-class-name", String.class).orElse("");
        if (!url.startsWith("jdbc:postgresql://") || !DRIVER.equals(driver)
                || !HikariDataSource.class.getName().equals(binder.bind("spring.datasource.type", String.class)
                        .orElse(HikariDataSource.class.getName()))) {
            throw new IllegalStateException("PostgreSQL datasource required");
        }
        for (String key : new String[]{"jndi-name", "jdbc-url", "hikari.jdbc-url", "hikari.driver-class-name",
                "hikari.data-source-class-name", "hikari.data-source-jndi", "xa.data-source-class-name"}) {
            if (binder.bind("spring.datasource." + key, String.class).isBound()) {
                throw new IllegalStateException("Alternate datasource settings are not supported");
            }
        }
        HikariDataSource pool = new HikariDataSource();
        try {
            pool.setDriverClassName(DRIVER);
            pool.setJdbcUrl(url);
            pool.setUsername(environment.getRequiredProperty("spring.datasource.username"));
            pool.setPassword(environment.getRequiredProperty("spring.datasource.password"));
            try (var connection = pool.getConnection()) {
                var metadata = connection.getMetaData();
                if (!"PostgreSQL".equals(metadata.getDatabaseProductName()) || metadata.getDatabaseMajorVersion() < 15
                        || !"gooci_console".equals(connection.getSchema())) {
                    throw new IllegalStateException("PostgreSQL 15+ and gooci_console schema required");
                }
            }
            return pool;
        } catch (SQLException | RuntimeException failure) {
            pool.close();
            throw failure;
        }
    }
}
