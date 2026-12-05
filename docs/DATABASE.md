# NetGuardian — Database

The source of truth is the Flyway SQL, validated by `scripts/validate-schema.sh`
(applies every migration to a throwaway PostgreSQL 16 with the per-service roles):

| Schema | Owner role | Migrations |
|---|---|---|
| `auth` | `auth_svc` | `backend/auth-service/src/main/resources/db/migration` |
| `inventory` | `inventory_svc` | `backend/device-service/src/main/resources/db/migration` |
| `monitoring` | `monitoring_svc` | `backend/monitoring-service/src/main/resources/db/migration` |
| `incident` | `incident_svc` | `backend/incident-service/src/main/resources/db/migration` |
| (read-only) | `analytics_svc` | `SELECT` on monitoring/incident/inventory, **not** `device_credential` |

## Entity map

```
auth        users ─< user_roles >─ roles            audit_event
inventory   site ─< network_segment
            site/segment ─< network_device >─ device_credential
            network_device ─< device_interface
            network_device ─< network_link >─ network_device   (documented topology)
            authorized_network ─< discovery_job ─< discovered_host
monitoring  monitoring_configuration (1 per device)  monitoring_rule
            device_monitoring_state (1 per device)   device_status_transition
            metric ─< metric_history (daily partitions)   metric ─< metric_rollup
            monitoring_check (daily partitions)       snmp_counter_state
            interface_status_event                    anomaly
incident    incident ─< incident_comment   incident ─< incident_event   incident ─< alert
```

Requested entities → tables: User `users`, Role `roles`, NetworkDevice `network_device`,
DeviceInterface `device_interface`, NetworkLink `network_link`, MonitoringConfiguration
`monitoring_configuration`, Metric `metric` (series + latest value), MetricHistory
`metric_history` (+ `metric_rollup`), MonitoringCheck `monitoring_check`, Alert `alert`,
Incident `incident`, IncidentComment `incident_comment`, Anomaly `anomaly`,
DeviceCredential `device_credential`.

## Conventions

- UUID primary keys for business entities; `BIGINT IDENTITY` for high-volume append-only rows.
- `TIMESTAMPTZ` everywhere, stored in UTC. `created_at`/`updated_at` on mutable rows,
  `version` for JPA optimistic locking on concurrently edited rows (device, incident, config).
- Enumerations are `VARCHAR` + `CHECK` (maps to `@Enumerated(STRING)`, easy to evolve).
- No cross-schema FKs. Device deletion → `device-service` calls
  `DELETE /internal/monitoring/devices/{id}` so monitoring data is purged.
- Configuration (`monitoring_configuration`, `monitoring_rule`, `device_credential`) is stored apart
  from collected data (`metric*`, `monitoring_check`, `*_event`, `anomaly`).

## Metric storage & retention

`metric` holds one row per series `(device, interface?, metric_key, source)`; history rows are
only `(metric_id, ts, value)` = ~40 bytes + index. Volume estimate: 200 devices × 20 interfaces ×
8 metrics / 5 min ≈ 9.2 M rows/day — hence daily range partitions and cheap `DROP TABLE` expiry.

| Data | Granularity | Default retention | Env var |
|---|---|---|---|
| `metric_history` | raw | 7 days | `RETENTION_RAW_DAYS` |
| `metric_rollup` `5m` | min/max/avg/count | 90 days | `RETENTION_ROLLUP_5M_DAYS` |
| `metric_rollup` `1h` | min/max/avg/count | 730 days | `RETENTION_ROLLUP_1H_DAYS` |
| `monitoring_check` | raw | 30 days | `RETENTION_CHECKS_DAYS` |
| status/interface events, anomalies, incidents | – | kept | – |

The hourly maintenance job calls `ensure_daily_partitions(...)`, computes rollups, then
`drop_partitions_before(...)`. A `DEFAULT` partition catches rows if the job is late.
Queries pick the resolution from the requested range: ≤ 24 h raw, ≤ 30 d `5m`, otherwise `1h`.

## Metric key catalog

| Key | Unit | Level | Origin |
|---|---|---|---|
| `icmp.reachable` | bool (0/1) | device | ICMP |
| `icmp.rtt_avg_ms`, `icmp.rtt_max_ms` | ms | device | ICMP |
| `icmp.loss_pct` | % | device | ICMP |
| `sys.uptime_s` | s | device | SNMP `sysUpTime` |
| `cpu.util_pct` | % | device | SNMP `hrProcessorLoad` (avg) |
| `mem.util_pct` | % | device | SNMP `hrStorage` (RAM) |
| `if.in_bps`, `if.out_bps` | bit/s | interface | Δ `ifHCIn/OutOctets` × 8 / Δt |
| `if.util_in_pct`, `if.util_out_pct` | % | interface | bps / speed |
| `if.in_errors`, `if.out_errors` | errors/s | interface | Δ `ifIn/OutErrors` / Δt |
| `if.in_discards`, `if.out_discards` | pkts/s | interface | Δ `ifIn/OutDiscards` / Δt |

## SNMP OIDs used (MIB-II / IF-MIB / HOST-RESOURCES-MIB)

`sysDescr 1.3.6.1.2.1.1.1.0`, `sysObjectID .1.2.0`, `sysUpTime .1.3.0`, `sysName .1.5.0`,
`sysLocation .1.6.0`; `ifTable 1.3.6.1.2.1.2.2.1` (`ifDescr .2`, `ifType .3`, `ifMtu .4`,
`ifSpeed .5`, `ifPhysAddress .6`, `ifAdminStatus .7`, `ifOperStatus .8`, `ifInDiscards .13`,
`ifInErrors .14`, `ifOutDiscards .19`, `ifOutErrors .20`, `ifInOctets .10`, `ifOutOctets .16`);
`ifXTable 1.3.6.1.2.1.31.1.1.1` (`ifName .1`, `ifHCInOctets .6`, `ifHCOutOctets .10`,
`ifHighSpeed .15`, `ifAlias .18`, `ifCounterDiscontinuityTime .19`);
`hrProcessorLoad 1.3.6.1.2.1.25.3.3.1.2`, `hrStorageTable 1.3.6.1.2.1.25.2.3.1`.
Missing OIDs (`noSuchObject`/`noSuchInstance`) are reported per OID and simply skipped.
