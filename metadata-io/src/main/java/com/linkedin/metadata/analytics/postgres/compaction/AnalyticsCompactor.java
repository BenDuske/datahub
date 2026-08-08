package com.linkedin.metadata.analytics.postgres.compaction;

import com.linkedin.metadata.analytics.postgres.AnalyticsMetricFamilies;
import com.linkedin.metadata.analytics.postgres.PgAnalyticsStoreRegistry;
import com.linkedin.metadata.analytics.postgres.PostgresAnalyticsStore;
import com.linkedin.metadata.analytics.postgres.PostgresAnalyticsUtc;
import java.sql.SQLException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import javax.annotation.Nonnull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Progressive hour → day → month compaction with watermark sealing. Hours seal when {@code now >=
 * hour_end + input_lag}.
 */
@Slf4j
@RequiredArgsConstructor
public class AnalyticsCompactor {

  private static final List<String> FAMILIES =
      List.of(
          AnalyticsMetricFamilies.DATAHUB_USAGE,
          AnalyticsMetricFamilies.API_USAGE,
          AnalyticsMetricFamilies.SYSTEM_USAGE);

  @Nonnull private final PgAnalyticsStoreRegistry registry;

  public void runOnce() {
    Instant now = Instant.now();
    for (PgAnalyticsStoreRegistry.StoreHandle handle : registry.allStores().values()) {
      if (!handle.getOptions().isRollupEnabled()) {
        continue;
      }
      try {
        compactStore(handle.getStore(), handle.getOptions().getInputLagSeconds(), now);
      } catch (SQLException e) {
        log.warn("pgAnalytics compaction failed for store {}", handle.getOptions().getName(), e);
      }
    }
  }

  void compactStore(
      @Nonnull PostgresAnalyticsStore store, int inputLagSeconds, @Nonnull Instant now)
      throws SQLException {
    // Seal last ~72 hours of closed hours (bounded lookback).
    Instant cursor = PostgresAnalyticsUtc.truncateToUtcHour(now).minus(72, ChronoUnit.HOURS);
    Instant openHour = PostgresAnalyticsUtc.truncateToUtcHour(now);
    while (cursor.isBefore(openHour)) {
      if (PostgresAnalyticsUtc.isHourSealable(cursor, now, inputLagSeconds)) {
        sealHour(store, cursor);
      }
      cursor = cursor.plus(1, ChronoUnit.HOURS);
    }

    Instant dayCursor = PostgresAnalyticsUtc.truncateToUtcDay(now).minus(14, ChronoUnit.DAYS);
    Instant openDay = PostgresAnalyticsUtc.truncateToUtcDay(now);
    while (dayCursor.isBefore(openDay)) {
      for (String family : FAMILIES) {
        if (store.isDayFullySealed(family, dayCursor)) {
          store.compactHoursToDay(family, dayCursor);
          store.upsertWatermark(
              AnalyticsMetricFamilies.LAYER_DAY,
              family,
              PostgresAnalyticsUtc.partitionKeyDay(dayCursor),
              dayCursor.plus(1, ChronoUnit.DAYS));
        }
      }
      dayCursor = dayCursor.plus(1, ChronoUnit.DAYS);
    }

    YearMonth openMonth = YearMonth.from(now.atZone(ZoneOffset.UTC));
    YearMonth monthCursor = openMonth.minusMonths(3);
    while (monthCursor.isBefore(openMonth)) {
      Instant monthStart = monthCursor.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
      for (String family : FAMILIES) {
        if (isMonthFullySealed(store, family, monthCursor)) {
          store.compactDaysToMonth(family, monthStart);
          store.upsertWatermark(
              AnalyticsMetricFamilies.LAYER_MONTH,
              family,
              PostgresAnalyticsUtc.partitionKeyMonth(monthStart),
              monthCursor.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        }
      }
      monthCursor = monthCursor.plusMonths(1);
    }
  }

  private void sealHour(@Nonnull PostgresAnalyticsStore store, @Nonnull Instant hourStart)
      throws SQLException {
    store.materializeDatahubUsageHourlyFromRaw(hourStart);
    for (String family : FAMILIES) {
      store.upsertWatermark(
          AnalyticsMetricFamilies.LAYER_HOUR,
          family,
          PostgresAnalyticsUtc.partitionKeyHour(hourStart),
          PostgresAnalyticsUtc.hourEndExclusive(hourStart));
    }
  }

  private static boolean isMonthFullySealed(
      PostgresAnalyticsStore store, String family, YearMonth month) throws SQLException {
    for (int day = 1; day <= month.lengthOfMonth(); day++) {
      Instant dayStart = month.atDay(day).atStartOfDay(ZoneOffset.UTC).toInstant();
      Instant sealed =
          store.getSealedThrough(
              AnalyticsMetricFamilies.LAYER_DAY,
              family,
              PostgresAnalyticsUtc.partitionKeyDay(dayStart));
      if (sealed == null) {
        return false;
      }
    }
    return true;
  }
}
