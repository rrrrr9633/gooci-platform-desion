package io.dsh.runtime.migration;

import io.dsh.runtime.control.*;
import io.dsh.runtime.persistence.CapacityGate;
import io.dsh.runtime.persistence.ConnectionPools;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "dsh.data.enabled", havingValue = "true")
@EnableConfigurationProperties({DataProperties.class, CapacityProperties.class})
public class DataConfiguration {
    @Bean SecretCipher dataSecretCipher(DataProperties properties) { return new SecretCipher(properties.masterKeyPath()); }
    /** The node's database concurrency; the business pool has exactly that many connections per target database. */
    @Bean CapacityGate capacityGate(CapacityProperties capacity) { return new CapacityGate(capacity.settings()); }
    @Bean(destroyMethod = "close") ConnectionPools businessPools(CapacityProperties capacity) { return new ConnectionPools(capacity.dbConcurrency()); }
    @Bean @DependsOn("controlFlyway")
    DataResourceService dataResources(DataSource ds, ControlProperties controlProperties, ControlService control,
                                      SecretCipher cipher, DataProperties properties, ConnectionPools pools, CapacityGate gate) {
        return new DataResourceService(ds, controlProperties.getSchema(), control, cipher, properties, pools, gate);
    }
    @Bean
    AppDeletionService appDeletionService(DataResourceService data, ControlService control, AppRevisionService revisions) {
        return new AppDeletionService(data, control, revisions);
    }
    @Bean
    SchemaService schemaService(DataSource ds, DataResourceService data, ControlService control) {
        return new SchemaService(ds, data, control);
    }
    @Bean
    DevDataService devData(DataResourceService data, AppRevisionService revisions, ControlService control) {
        return new DevDataService(data, revisions, control);
    }
    @Bean
    PublishService publishService(DataSource ds, DataResourceService data, SchemaService schemas, AppRevisionService revisions, ControlService control) {
        return new PublishService(ds, data, schemas, revisions, control);
    }
}
