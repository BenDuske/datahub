---
title: "pgAnalytics: PostgreSQL Analytics Store"
---

# pgAnalytics: Multi-Source Analytics Store

## Purpose

pgAnalytics is an optional PostgreSQL store for **product and operational analytics**:

- **`datahub_usage`** — UI/product usage events (raw + chart rollups)
- **`api_usage`** — request/aggregation flush metrics from the OSS usage metric registry (including MAU distincts)
- **`system_usage`** — inventory gauges (entity counts)

It is **not** the same subsystem as [pgTimeseries](./pgtimeseries-design.md) (aspect history). Domains stay separate; ops patterns (partman, pools, SqlSetup, multi-store registry) are mirrored.

Durable aggregation lives in Postgres only. This feature does **not** add a new GraphQL analytics API or an external publish path.

## Modes

| Mode                       | Config                                                         | Behavior                                                                |
| -------------------------- | -------------------------------------------------------------- | ----------------------------------------------------------------------- |
| **Disabled (default)**     | `DATAHUB_PGANALYTICS_ENABLED=false`                            | No analytics DDL/pool                                                   |
| **Schema + dual path**     | `enabled=true`, usage-events still `elasticsearch`             | SqlSetup creates tables; product charts stay on search until SoT switch |
| **Postgres SoT (product)** | `enabled=true`, `DATAHUB_USAGE_EVENTS_IMPLEMENTATION=postgres` | MAE indexes into `*_event`; GraphQL product charts use JDBC             |
| **api_usage flush**        | `DATAHUB_PGANALYTICS_API_USAGE_FLUSH_ENABLED=true`             | `UsageFlushSink` merges into UTC-hour rollups + distinct sidecars       |
| **Entity counts**          | `DATAHUB_PGANALYTICS_ENTITY_COUNT_SINK_ENABLED=true`           | `EntityCountMetricsSink` writes `latest` hourly gauges                  |

## Storage model

| Table                   | Role                                                                                           |
| ----------------------- | ---------------------------------------------------------------------------------------------- |
| `{prefix}_event`        | Raw facts (primarily `datahub_usage`), RANGE on `event_time`                                   |
| `{prefix}_rollup`       | Hour/day/month aggregates (`grain`, `metric_family`, `metric_name`, `merge_kind`, `group_key`) |
| `{prefix}_distinct_set` | Identity sidecars for `merge_kind=distinct` (MAU)                                              |
| `{prefix}_watermark`    | Seal ledger for progressive compaction                                                         |

**Merge kinds** (from the usage metric registry): `additive`, `distinct`, `latest`.

**Seal rule:** an hour is sealable when `now >= hour_end + input_lag` (default 900s). Open hours are never watermarked. Day/month compactors only read sealed children.

**Query rule:** product charts use rollups only when requested grain is **≥ hour** and the range is fully sealed; otherwise raw within retention. Sub-hour historical charts require raw retention.

## Progressive compaction

1. Seal closed hours (materialize `datahub_usage` `event_count` by `event_type` into hourly rollups)
2. Compact sealed hour → day (sum additive; union distincts; last-wins latest)
3. Compact sealed day → month
4. Per-parent partman retention (raw vs rollup/distinct tiers)

## Configuration

```bash
DATAHUB_PGANALYTICS_ENABLED=true
DATAHUB_USAGE_EVENTS_IMPLEMENTATION=postgres
DATAHUB_PGANALYTICS_MAINTENANCE_CRON_ENABLED=true
# Optional sinks (default off):
# DATAHUB_PGANALYTICS_API_USAGE_FLUSH_ENABLED=true
# DATAHUB_PGANALYTICS_ENTITY_COUNT_SINK_ENABLED=true
```

Optional multi-store overlay: `DATAHUB_PGANALYTICS_CONFIG_FILE` (Spring resource URI). Routing keys are **`metric_family`** values (`datahub_usage`, `api_usage`, `system_usage`).

Registry metrics for `system_usage` / `datahub_usage` live alongside `api_usage` in
`usage_metric_registry.yaml`.

## Docker Compose

Postgres quickstart/debug profiles enable **exclusive** pgAnalytics product SoT by default
(`DATAHUB_PGANALYTICS_ENABLED=true`, `DATAHUB_USAGE_EVENTS_IMPLEMENTATION=postgres`). Override
`DATAHUB_USAGE_EVENTS_IMPLEMENTATION=elasticsearch` to keep the search index as SoT.
