package com.yanwei.platform.config;

import com.zaxxer.hikari.HikariDataSource;
import java.util.Arrays;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;

/** The shadow build and the explicit Spring profile must be selected together. */
@Configuration(proxyBeanMethods = false)
public class ShadowDatabaseConfig {
    private static final Pattern SHADOW_URL = Pattern.compile(
            "jdbc:postgresql://(?:[a-zA-Z0-9._-]+|\\[[a-fA-F0-9:]+]):([0-9]{1,5})/yanwei_shadow"
                    + "(?:\\?currentSchema=yanwei)?");

    @Bean
    static BeanFactoryPostProcessor verifyDatabaseSelection(Environment environment) {
        boolean packaged = new ClassPathResource("application-postgresql.yml").exists();
        boolean active = Arrays.asList(environment.getActiveProfiles()).contains("postgresql");
        checkSelection(packaged, active, environment.getProperty("spring.sql.init.mode"));
        return beanFactory -> { };
    }

    static void checkSelection(boolean packaged, boolean active, String initialization) {
        if (packaged != active) {
            throw new IllegalStateException("PostgreSQL requires both -Ppostgresql and Spring profile postgresql");
        }
        if (active && !"never".equalsIgnoreCase(initialization)) {
            throw new IllegalStateException("SQL initialization must be disabled for the shadow database");
        }
    }

    @Bean
    @Profile("postgresql")
    public HikariDataSource shadowDataSource() {
        return createPool(System::getenv);
    }

    // A dedicated pool avoids Spring's generic datasource and Hikari override properties.
    HikariDataSource createPool(Function<String, String> variables) {
        HikariDataSource pool = new HikariDataSource();
        configureTarget(pool, variables);
        pool.setDriverClassName("org.postgresql.Driver");
        pool.addDataSourceProperty("currentSchema", "yanwei");
        pool.setSchema("yanwei");
        // MyBatis-Plus supplies ID to prepareStatement. PG must fold it to id, not RETURNING "ID".
        pool.addDataSourceProperty("quoteReturningIdentifiers", "false");
        return pool;
    }

    protected void configureTarget(HikariDataSource pool, Function<String, String> variables) {
        String url = required(variables, "YANWEI_PG_URL");
        var target = SHADOW_URL.matcher(url);
        if (!target.matches() || Integer.parseInt(target.group(1)) < 1 || Integer.parseInt(target.group(1)) > 65535) {
            throw new IllegalStateException("YANWEI_PG_URL requires an explicit port and /yanwei_shadow, optionally ?currentSchema=yanwei");
        }
        pool.setJdbcUrl(url);
        pool.setUsername(required(variables, "YANWEI_PG_USERNAME"));
        pool.setPassword(required(variables, "YANWEI_PG_PASSWORD"));
    }

    private static String required(Function<String, String> variables, String name) {
        String value = variables.apply(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing environment variable: " + name);
        }
        return value;
    }
}
