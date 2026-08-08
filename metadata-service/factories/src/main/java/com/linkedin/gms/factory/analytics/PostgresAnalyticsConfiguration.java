package com.linkedin.gms.factory.analytics;

import com.linkedin.metadata.analytics.postgres.PgAnalyticsStoreRegistry;
import com.linkedin.metadata.analytics.postgres.compaction.AnalyticsCompactor;
import com.linkedin.metadata.analytics.postgres.flush.PostgresAnalyticsEntityCountSink;
import com.linkedin.metadata.analytics.postgres.flush.PostgresAnalyticsUsageFlushSink;
import com.linkedin.metadata.systemmetadata.metrics.EntityCountMetricsSink;
import com.linkedin.metadata.usage.flush.UsageFlushSink;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
@Configuration
@ConditionalOnBean(PgAnalyticsStoreRegistry.class)
public class PostgresAnalyticsConfiguration {

  @Bean
  AnalyticsCompactor analyticsCompactor(PgAnalyticsStoreRegistry registry) {
    return new AnalyticsCompactor(registry);
  }

  @Bean
  @ConditionalOnProperty(
      name = "postgres.pgAnalytics.sinks.apiUsageFlushEnabled",
      havingValue = "true")
  UsageFlushSink postgresAnalyticsUsageFlushSink(PgAnalyticsStoreRegistry registry) {
    return new PostgresAnalyticsUsageFlushSink(registry);
  }

  @Bean
  @ConditionalOnProperty(
      name = "postgres.pgAnalytics.sinks.entityCountEnabled",
      havingValue = "true")
  EntityCountMetricsSink postgresAnalyticsEntityCountSink(PgAnalyticsStoreRegistry registry) {
    return new PostgresAnalyticsEntityCountSink(registry);
  }

  @EnableScheduling
  @Configuration
  @ConditionalOnProperty(
      name = "postgres.pgAnalytics.maintenance.rollupEnabled",
      havingValue = "true",
      matchIfMissing = true)
  @ConditionalOnBean(AnalyticsCompactor.class)
  static class RollupScheduling {
    private final AnalyticsCompactor compactor;

    RollupScheduling(AnalyticsCompactor compactor) {
      this.compactor = compactor;
    }

    @Scheduled(cron = "${postgres.pgAnalytics.maintenance.rollupCron:0 */15 * * * *}")
    public void rollup() {
      try {
        compactor.runOnce();
      } catch (Exception e) {
        log.warn("Scheduled pgAnalytics rollup failed", e);
      }
    }
  }
}
