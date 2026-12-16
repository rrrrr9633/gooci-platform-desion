package io.dsh.runtime.control;

import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.flywaydb.core.Flyway;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ControlProperties.class)
public class ControlConfiguration {
    @Bean(name = "controlFlyway", initMethod = "migrate")
    Flyway controlFlyway(DataSource dataSource, ControlProperties properties) {
        var schema = ControlProperties.validateSchema(properties.getSchema());
        return Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                .locations("classpath:db/control").cleanDisabled(true).load();
    }

    @Bean
    @DependsOn("controlFlyway")
    ControlService controlService(DataSource dataSource, ControlProperties properties) {
        return new ControlService(dataSource, properties.getSchema());
    }

    @Bean
    @DependsOn("controlFlyway")
    SourceValidationService sourceValidationService(DataSource dataSource, ControlProperties properties,
                                                     ObjectProvider<SourceValidator> validators) {
        return new SourceValidationService(dataSource, properties.getSchema(), validators::getIfAvailable);
    }

    @Bean
    @DependsOn("controlFlyway")
    AppRevisionService appRevisionService(DataSource dataSource, ControlProperties properties, ControlService control,
                                         SourceValidationService validations) {
        return new AppRevisionService(dataSource, properties.getSchema(), control, validations);
    }
}
