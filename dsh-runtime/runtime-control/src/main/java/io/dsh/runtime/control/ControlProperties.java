package io.dsh.runtime.control;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("dsh.control")
public class ControlProperties {
    private String schema = "dsh_runtime_control";

    public String getSchema() { return schema; }
    public void setSchema(String schema) { this.schema = schema; }

    public static String validateSchema(String schema) {
        if (schema == null || !schema.matches("[a-z][a-z0-9_]{0,62}")
                || schema.equals("public") || schema.equals("information_schema") || schema.startsWith("pg_")) {
            throw new IllegalArgumentException("Invalid dedicated control schema");
        }
        return schema;
    }
}
