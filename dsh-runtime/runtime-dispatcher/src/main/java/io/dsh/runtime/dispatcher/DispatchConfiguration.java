package io.dsh.runtime.dispatcher;

import io.dsh.runtime.control.AppRevisionService;
import io.dsh.runtime.control.SourceValidator;
import io.dsh.runtime.migration.CapacityProperties;
import io.dsh.runtime.migration.DataResourceService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Requires dsh.data.enabled: functions run against the application schema of their environment. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "dsh.dispatch.enabled", havingValue = "true")
@EnableConfigurationProperties(DispatchProperties.class)
public class DispatchConfiguration {
    @Bean(destroyMethod = "close")
    WorkerPool workerPool(DispatchProperties properties, CapacityProperties capacity) {
        int slots = properties.workerSlots();
        int workers = properties.workers() != null && properties.workers() > 0 ? properties.workers()
                : Math.max(1, (capacity.dbConcurrency() + slots - 1) / slots);
        return new WorkerPool(properties.workerCommand(), new WorkerPool.Settings(workers, slots,
                properties.workerReuse(), properties.workerMaxAgeMs(), properties.startupBudgetMs()), FunctionDispatcher::executionIdOf);
    }

    @Bean
    SourceValidator sourceValidator(WorkerPool pool) { return new WorkerSourceValidator(pool); }

    @Bean
    FunctionDispatcher functionDispatcher(AppRevisionService revisions, DataResourceService data, DispatchProperties properties, WorkerPool pool) {
        return new FunctionDispatcher(revisions, data, properties, pool);
    }
}
