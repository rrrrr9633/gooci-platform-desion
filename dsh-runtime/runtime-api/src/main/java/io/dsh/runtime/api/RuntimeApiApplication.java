package io.dsh.runtime.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

@SpringBootApplication(scanBasePackages = {"io.dsh.runtime.api", "io.dsh.runtime.control", "io.dsh.runtime.migration", "io.dsh.runtime.dispatcher"}, exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan("io.dsh.runtime.api")
@EnableScheduling
public class RuntimeApiApplication {
    public static void main(String[] args) {
        // Hikari validates a pooled connection on checkout when it was idle longer than this (default 0.5 s): one extra
        // round trip per call at moderate load. Idle connections are probed in the background instead (keepalive).
        if (System.getProperty("com.zaxxer.hikari.aliveBypassWindowMs") == null)
            System.setProperty("com.zaxxer.hikari.aliveBypassWindowMs", "5000");
        SpringApplication.run(RuntimeApiApplication.class, args);
    }
}
