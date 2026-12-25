# opik

A Helm chart for Comet Opik

![Version: 2.5.16](https://img.shields.io/badge/Version-2.5.16-informational?style=flat-square) ![Type: application](https://img.shields.io/badge/Type-application-informational?style=flat-square) ![AppVersion: 2.5.16](https://img.shields.io/badge/AppVersion-2.5.16-informational?style=flat-square)
[![Artifact Hub](https://img.shields.io/endpoint?url=https://artifacthub.io/badge/repository/opik)](https://artifacthub.io/packages/search?repo=opik)

# Run Comet Opik with Helm

## Installation Prerequisites for local installation

- Docker - https://docs.docker.com/engine/install/

- kubectl - https://kubernetes.io/docs/tasks/tools/#kubectl

- Helm - https://helm.sh/docs/intro/install/
requires Helm 3.10+ or Helm 4.x

- minikube - https://minikube.sigs.k8s.io/docs/start

- more tools:
    - **`bash`** completion / `zsh` completion
    - `kubectx` and `kubens` - easy switch context/namespaces for kubectl -  https://github.com/ahmetb/kubectx

## Run k8s cluster locally

Start your `minikube` cluster https://minikube.sigs.k8s.io/docs/start/

```bash
minikube start
```

## Installing the Chart

### Using helm chart from Helm repo

Add Opik Helm repo
```bash
helm repo add opik https://comet-ml.github.io/opik/
helm repo update
```

Set VERSION you want to install and run helm install

```bash
VERSION=0.1.0
helm upgrade --install opik -n opik --create-namespace opik/opik \
    --set component.backend.image.tag=$VERSION --set component.frontend.image.tag=$VERSION
```

### Using helm chart from git repository

```bash
git clone git@github.com:comet-ml/opik.git
```

Go to the chart folder, set VERSION you want to install and run helm install

```bash
cd deployment/helm_chart/opik
helm dependency build
VERSION=0.1.0
helm upgrade --install opik -n opik --create-namespace -f values.yaml \
    --set component.backend.image.tag=$VERSION --set component.frontend.image.tag=$VERSION
```

## Open application

You can port-forward any service you need to your local machine. For Opik Frontend and Backend api run
```console
$ kubectl port-forward -n opik svc/opik-frontend 5173
```
Open http://localhost:5173 in your browser

Call opik api on http://localhost:5173/api

# Helm Chart Details

## Requirements

| Repository | Name | Version |
|------------|------|---------|
| https://comet-ml.github.io/comet-mysql-helm/ | mysql | 1.0.7 |
| https://docs.altinity.com/clickhouse-operator/ | altinity-clickhouse-operator | 0.27.1 |
| oci://ghcr.io/comet-ml/charts | opik-mcp | 3.0.16 |
| oci://registry-1.docker.io/cloudpirates | minio | 0.10.0 |
| oci://registry-1.docker.io/cloudpirates | redis | 0.23.0 |
| oci://registry-1.docker.io/cloudpirates | zookeeper | 0.6.0 |

## Values

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| affinity | object | `{}` |  |
| alerts.awsEventBridge.enabled | bool | `false` |  |
| alerts.awsEventBridge.eventBus | string | `""` |  |
| alerts.awsEventBridge.region | string | `""` |  |
| altinity-clickhouse-operator.crdHook.image.repository | string | `"alpine/kubectl"` |  |
| altinity-clickhouse-operator.crdHook.image.tag | string | `"1.38.0"` |  |
| altinity-clickhouse-operator.enabled | bool | `true` |  |
| altinity-clickhouse-operator.metrics.enabled | bool | `false` |  |
| altinity-clickhouse-operator.serviceMonitor.enabled | bool | `false` |  |
| altinity-clickhouse-operator.serviceMonitor.interval | string | `""` |  |
| basicAuth | bool | `false` |  |
| caCerts.additionalCACerts | list | `nil` | Additional Certificate Authority Certificates to trust. Each list entry has two keys: `name` and `content`. `name` should be a unique identifier. content Should be PEM formated Public Certificate contents. |
| caCerts.additionalCACertsInSecret | bool | `false` | Certificates are Public Keys + Metadata, but some organizations may still prefer storing these in Secrets. |
| caCerts.existingAdditionalCACertsRef | string | `nil` | If there is an existing ConfigMap containing the additional CA Certificates you can provide its name here instead of creatinga a new one. If `additionalCACertsInSecret` is `true` we will look for this name in Secrets. |
| caCerts.overwriteJavaCATrustStore.enabled | bool | `false` | If enabled we will not inject additional CA Certificates to the Java TrustStore, but instead will mount a given volume containing a Java Trust Store to replace the default one in the containers. |
| caCerts.overwriteJavaCATrustStore.subPath | string | `"cacerts"` | The sub-path of the valid Java Trust Store to mount from the volume. |
| caCerts.overwriteJavaCATrustStore.volume | object | `{}` | A Kubernetes Volume definition which will contain a valid Java Trust Store. See https://kubernetes.io/docs/reference/kubernetes-api/config-and-storage-resources/volume/ for valid parameters. |
| chartMigration.enabled | bool | `true` |  |
| chartMigration.image | string | `"alpine/kubectl:1.38.0"` |  |
| chartMigration.nodeSelector | object | `{}` |  |
| chartMigration.serviceAccountName | string | `""` |  |
| chartMigration.tolerations | list | `[]` |  |
| clickhouse.additionalProfiles | list | `[{"name":"default","settings":{"distributed_background_insert_batch":1,"distributed_background_insert_split_batch_on_failure":1,"prefer_localhost_replica":0}}]` | Extra ClickHouse settings profiles. Wins over the operator's own defaults; carries the Distributed insert-queue baseline on `default`. A values file declaring its own list must repeat that entry — Helm replaces lists rather than merging them. |
| clickhouse.adminUser.password | string | `"opik"` |  |
| clickhouse.adminUser.useSecret.enabled | bool | `false` |  |
| clickhouse.adminUser.username | string | `"opik"` |  |
| clickhouse.backup.command[0] | string | `"/bin/bash"` |  |
| clickhouse.backup.command[1] | string | `"-cx"` |  |
| clickhouse.backup.command[2] | string | `"export backupname=backup$(date +'%Y%m%d%H%M')\necho \"BACKUP ALL EXCEPT DATABASE system TO S3('${CLICKHOUSE_BACKUP_BUCKET}/${backupname}/', '$ACCESS_KEY', '$SECRET_KEY');\" > /tmp/backQuery.sql\nclickhouse-client -h clickhouse-opik-clickhouse --send_timeout 600000 --receive_timeout 600000 --port 9000 --queries-file=/tmp/backQuery.sql"` |  |
| clickhouse.backup.enabled | bool | `false` |  |
| clickhouse.backup.extraEnv | object | `{}` |  |
| clickhouse.backup.restore.activeDeadlineSeconds | int | `86400` |  |
| clickhouse.backup.restore.affinity | object | `{}` |  |
| clickhouse.backup.restore.backupName | string | `""` | Name of the backup to restore, REQUIRED when createJob is true (Helm rendering fails otherwise). Must be a `name` from the backup server's `/backup/list`, e.g. "2026-01-16" — a backup the backup server created. Backups written by the SQL-based CronJob above cannot be restored by it. |
| clickhouse.backup.restore.createJob | bool | `false` |  |
| clickhouse.backup.restore.extraEnv | object | `{}` |  |
| clickhouse.backup.restore.image | string | `"amazon/aws-cli:2.44.6"` |  |
| clickhouse.backup.restore.nodeSelector | object | `{}` |  |
| clickhouse.backup.restore.resources.limits.cpu | string | `"10m"` |  |
| clickhouse.backup.restore.resources.limits.memory | string | `"64Mi"` |  |
| clickhouse.backup.restore.resources.requests.cpu | string | `"10m"` |  |
| clickhouse.backup.restore.resources.requests.memory | string | `"32Mi"` |  |
| clickhouse.backup.restore.tolerations | list | `[]` |  |
| clickhouse.backup.schedule | string | `"0 0 * * *"` |  |
| clickhouse.backup.serviceAccount.annotations | object | `{}` |  |
| clickhouse.backup.serviceAccount.create | bool | `false` |  |
| clickhouse.backup.serviceAccount.name | string | `""` |  |
| clickhouse.backup.successfulJobsHistoryLimit | int | `1` |  |
| clickhouse.backupServer.dedicatedUser | object | `{"additionalGrants":[],"enabled":false,"grants":["GRANT SELECT ON system.*","GRANT SHOW ON *.*","GRANT ALTER FREEZE PARTITION ON *.*"],"integrationTablesGrants":["GRANT CREATE TABLE, DROP TABLE ON system.backup_actions","GRANT CREATE TABLE, DROP TABLE ON system.backup_list","GRANT CREATE TABLE, DROP TABLE ON system.backup_version","GRANT URL ON *.*"],"networks":["127.0.0.1","::1"],"password":"","password_key":"","restoreGrants":["GRANT ALL ON *.*","REVOKE ACCESS MANAGEMENT ON *.*","REVOKE NAMED COLLECTION ADMIN ON *.*","REVOKE SHOW NAMED COLLECTIONS SECRETS ON *.*"],"secretname":"","username":"opikbackup"}` | A ClickHouse user of its own for the clickhouse-backup sidecar, passed to it as CLICKHOUSE_USERNAME/PASSWORD. Disabled, the sidecar logs in as its `env` says. The password is `password`, or with `clickhouse.adminUser.useSecret.enabled` the key `password_key` (default `<username>_pass`) of Secret `secretname` (default `clickhouse.adminUser.secretname`). Create the key before enabling: without it the sidecar can't start, so the ClickHouse pod never becomes Ready. |
| clickhouse.backupServer.dedicatedUser.additionalGrants | list | `[]` | Extra GRANT statements, e.g. `GRANT SYSTEM SYNC REPLICA ON *.*` with `CLICKHOUSE_SYNC_REPLICATED_TABLES` |
| clickhouse.backupServer.dedicatedUser.grants | list | `["GRANT SELECT ON system.*","GRANT SHOW ON *.*","GRANT ALTER FREEZE PARTITION ON *.*"]` | GRANT statements a backup needs; rendered with `tpl`, like `additionalGrants` |
| clickhouse.backupServer.dedicatedUser.integrationTablesGrants | list | `["GRANT CREATE TABLE, DROP TABLE ON system.backup_actions","GRANT CREATE TABLE, DROP TABLE ON system.backup_list","GRANT CREATE TABLE, DROP TABLE ON system.backup_version","GRANT URL ON *.*"]` | Added while `env.API_CREATE_INTEGRATION_TABLES` is true, for the sidecar's `system.backup_*` tables |
| clickhouse.backupServer.dedicatedUser.networks | list | `["127.0.0.1","::1"]` | IPs the user may log in from; the sidecar uses the pod's loopback. The operator also adds its `host_regexp`, which admits this installation's ClickHouse pods. |
| clickhouse.backupServer.dedicatedUser.restoreGrants | list | `["GRANT ALL ON *.*","REVOKE ACCESS MANAGEMENT ON *.*","REVOKE NAMED COLLECTION ADMIN ON *.*","REVOKE SHOW NAMED COLLECTIONS SECRETS ON *.*"]` | Added while `clickhouse.backup.restore.createJob` is true: the restore job drives this sidecar, and a restore creates and fills every table. They load without a restart; set `createJob` back to false after the restore. The REVOKEs leave out what a users.xml user without `grants` doesn't get either. |
| clickhouse.backupServer.enabled | bool | `false` |  |
| clickhouse.backupServer.env.ALLOW_EMPTY_BACKUPS | bool | `true` |  |
| clickhouse.backupServer.env.API_CREATE_INTEGRATION_TABLES | bool | `true` |  |
| clickhouse.backupServer.env.API_LISTEN | string | `"0.0.0.0:7171"` |  |
| clickhouse.backupServer.env.LOG_LEVEL | string | `"info"` |  |
| clickhouse.backupServer.extraVolumeMounts | list | `[]` | Additional volume mounts for the `clickhouse-backup` container. The mount name can reference a CHI `volumeClaimTemplate` defined in `clickhouse.extraVolumeClaimTemplates` (matched by name), or a volume defined in `extraVolumes` above. |
| clickhouse.backupServer.extraVolumes | list | `[]` | Additional volumes to add to the ClickHouse pod when the backup server is enabled. Use this for non-PVC volume types (emptyDir, configMap, secret, hostPath, etc.). For persistent storage, prefer using `clickhouse.extraVolumeClaimTemplates` to define a CHI-managed PVC and reference its name directly in `extraVolumeMounts` below (the clickhouse operator matches volumeMount names to volumeClaimTemplate names automatically). Note that `clickhouse-backup` writes local backups to `/var/lib/clickhouse/backup/` by default (on the same filesystem as ClickHouse data to preserve hard links). Mounting a separate volume at that path will cause backups to use full copies instead of hard links. |
| clickhouse.backupServer.image | string | `"altinity/clickhouse-backup:2.8.5"` |  |
| clickhouse.backupServer.monitoring.additionalLabels | object | `{}` |  |
| clickhouse.backupServer.monitoring.annotations | object | `{}` |  |
| clickhouse.backupServer.monitoring.enabled | bool | `false` |  |
| clickhouse.backupServer.monitoring.service.ports[0].name | string | `"ch-backup-rest"` |  |
| clickhouse.backupServer.monitoring.service.ports[0].port | int | `80` |  |
| clickhouse.backupServer.monitoring.service.ports[0].targetPort | int | `7171` |  |
| clickhouse.backupServer.monitoring.service.type | string | `"ClusterIP"` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.additionalLabels | object | `{}` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.annotations | object | `{}` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.enabled | bool | `false` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.honorLabels | bool | `false` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.interval | string | `"60s"` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.metricRelabelings | list | `[]` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.namespace | string | `""` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.podTargetLabels | list | `[]` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.portName | string | `""` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.relabelings | list | `[]` |  |
| clickhouse.backupServer.monitoring.serviceMonitor.scrapeTimeout | string | `"30s"` |  |
| clickhouse.backupServer.port | int | `7171` |  |
| clickhouse.backupServer.securityContext | object | `{"allowPrivilegeEscalation":false}` | securityContext of the clickhouse-backup sidecar; it inherits the pod's uid 101, so it needs the same explicit allowPrivilegeEscalation as `clickhouse.securityContext`. |
| clickhouse.backupServer.service.name | string | `""` |  |
| clickhouse.backupServer.service.port | string | `""` |  |
| clickhouse.clusterSecret | object | `{}` | Interserver secret for the cluster, rendered as `clusters[].secret`. With one, a replica runs a forwarded query as the user who sent it. `{auto: "true"}` lets the operator generate and store it; `{valueFrom: {secretKeyRef: {name, key}}}` uses your own. Changing it restarts ClickHouse. |
| clickhouse.configuration.files."conf.d/memory.xml" | string | `"<yandex>\n  <max_server_memory_usage_to_ram_ratio>0.85</max_server_memory_usage_to_ram_ratio>\n</yandex>\n"` |  |
| clickhouse.configuration.files."conf.d/profiles.xml" | string | `"<clickhouse>\n  <profiles>\n    <default>\n        <max_bytes_ratio_before_external_sort>0.2</max_bytes_ratio_before_external_sort>\n        <max_bytes_ratio_before_external_group_by>0.2</max_bytes_ratio_before_external_group_by>\n        <!-- CH 25.8 made the experimental Time type opt-in; required for fresh installs to replay migration 000030. -->\n        <enable_time_time64_type>1</enable_time_time64_type>\n        <!-- the new CH 25.x default (1) makes FINAL reads on skip-indexed tables over-read massively; our queries already prune on the PK/project_id, so exact mode isn't needed. -->\n        <use_skip_indexes_if_final_exact_mode>0</use_skip_indexes_if_final_exact_mode>\n    </default>\n  </profiles>\n</clickhouse>\n"` |  |
| clickhouse.configuration.files."conf.d/system_tables.xml" | string | `"<clickhouse>\n  <opentelemetry_span_log remove=\"1\"/>\n  <asynchronous_metric_log remove=\"1\"/>\n  <processors_profile_log remove=\"1\"/>\n  <text_log remove=\"1\"/>\n  <trace_log remove=\"1\"/>\n  <blob_storage_log remove=\"1\"/>\n  <error_log>\n      <engine>\n          ENGINE MergeTree\n          PARTITION BY toYYYYMM(event_date)\n          ORDER BY (event_date, event_time)\n          TTL event_date + toIntervalDay(30)\n          SETTINGS index_granularity = 8192\n      </engine>\n      <database>system</database>\n      <table>error_log</table>\n  </error_log>\n  <latency_log>\n      <engine>\n          ENGINE = MergeTree\n          PARTITION BY toYYYYMM(event_date)\n          ORDER BY (event_date, event_time)\n          TTL event_date + toIntervalDay(30)\n          SETTINGS index_granularity = 8192\n      </engine>\n      <database>system</database>\n      <table>latency_log</table>\n  </latency_log>\n  <metric_log>\n      <engine>\n          ENGINE = MergeTree\n          PARTITION BY toYYYYMM(event_date)\n          ORDER BY (event_date, event_time)\n          TTL event_date + toIntervalDay(30)\n          SETTINGS index_granularity = 8192\n      </engine>\n      <database>system</database>\n      <table>metric_log</table>\n  </metric_log>\n  <query_metric_log>\n      <engine>\n          ENGINE = MergeTree\n          PARTITION BY toYYYYMM(event_date)\n          ORDER BY (event_date, event_time)\n          TTL event_date + toIntervalDay(30)\n          SETTINGS index_granularity = 8192\n      </engine>\n      <database>system</database>\n      <table>query_metric_log</table>\n  </query_metric_log>\n</clickhouse>\n"` |  |
| clickhouse.configuration.files."conf.d/timezone.xml" | string | `"<clickhouse>\n  <timezone>UTC</timezone>\n</clickhouse>\n"` |  |
| clickhouse.enabled | bool | `true` |  |
| clickhouse.extraPodTemplates | list | `[]` |  |
| clickhouse.extraServiceTemplates | list | `[]` |  |
| clickhouse.extraVolumeClaimTemplates | list | `[]` |  |
| clickhouse.extraVolumeMounts | list | `[]` | Additional volume mounts for the ClickHouse server container. Use this to mount volumes that ClickHouse server needs direct access to, such as a backup disk for embedded backups (BACKUP TO Disk(...)). The mount name can reference a CHI volumeClaimTemplate defined in `clickhouse.extraVolumeClaimTemplates` (matched by name automatically by the ClickHouse operator), or a volume defined in `clickhouse.extraVolumes`. |
| clickhouse.extraVolumes | list | `[]` | Additional pod-level volumes for the ClickHouse pod, independent of the backup server sidecar. Use this for non-PVC volume types (configMap, secret, emptyDir, hostPath, etc.) that should be available to the ClickHouse server container. For persistent storage, prefer defining a CHI-managed PVC via `clickhouse.extraVolumeClaimTemplates` and referencing it by name in `extraVolumeMounts` above. |
| clickhouse.forceMerge | object | `{"enabled":false,"maxBytesToMergeAtMaxSpaceInPool":429496729600,"minAgeSeconds":604800,"numberOfFreeEntriesInPoolToLowerMaxSizeOfMerge":8,"onPartitionOnly":false}` | LWD reclaim: force-merge parts that stopped taking writes, so lightweight-deleted rows are physically removed. Renders conf.d/merge_tree.xml. Off by default: the first rollout makes every old part eligible at once, which on a large install fills the merge pool for hours and blocks mutations (deletes). Size the backlog first (self-host Kubernetes docs). Charts 2.2.78 through the release before this flag enabled it by default; upgrading drops it and rolls ClickHouse once, so set `enabled: true` to keep it. |
| clickhouse.forceMerge.maxBytesToMergeAtMaxSpaceInPool | int | `429496729600` | Largest merge allowed (max_bytes_to_merge_at_max_space_in_pool). 400 GiB: month-sized parts outgrow the 150 GiB ClickHouse default. |
| clickhouse.forceMerge.minAgeSeconds | int | `604800` | A part quiet for this long becomes eligible for force-merge (min_age_to_force_merge_seconds). |
| clickhouse.forceMerge.numberOfFreeEntriesInPoolToLowerMaxSizeOfMerge | int | `8` | Below this many free pool slots, the largest merges are throttled so they cannot starve the pool (number_of_free_entries_in_pool_to_lower_max_size_of_merge). |
| clickhouse.forceMerge.onPartitionOnly | bool | `false` | false: per part. true: only once the whole partition is quiet, so a partition still taking writes never becomes eligible (min_age_to_force_merge_on_partition_only). |
| clickhouse.image | string | `"clickhouse/clickhouse-server:26.8.72.6"` |  |
| clickhouse.lifecycle | object | `{}` |  |
| clickhouse.livenessProbe.failureThreshold | int | `10` |  |
| clickhouse.livenessProbe.httpGet.path | string | `"/ping"` |  |
| clickhouse.livenessProbe.httpGet.port | int | `8123` |  |
| clickhouse.livenessProbe.initialDelaySeconds | int | `60` |  |
| clickhouse.livenessProbe.periodSeconds | int | `30` |  |
| clickhouse.livenessProbe.timeoutSeconds | int | `5` |  |
| clickhouse.logsLevel | string | `"information"` |  |
| clickhouse.logsMaxCount | int | `3` | Rotated file logs kept (applies to both the server and error log) |
| clickhouse.logsMaxSize | string | `"100M"` | Rotation cap for the ClickHouse file logs. No volume is mounted for them, so they land on the node's root disk |
| clickhouse.monitoring.additionalGrants | list | `[]` | Extra GRANT statements, e.g. column-level SELECT on tables a dashboard reads. Both lists are rendered with `tpl`, so one list can name each install's database: `ON {{ .Values.component.backend.env.ANALYTICS_DB_DATABASE_NAME }}.traces` |
| clickhouse.monitoring.additionalLabels | object | `{}` |  |
| clickhouse.monitoring.annotations | object | `{}` |  |
| clickhouse.monitoring.enabled | bool | `false` |  |
| clickhouse.monitoring.grants | list | `["GRANT SELECT ON system.*","GRANT REMOTE ON *.*"]` | GRANT statements for the monitoring user; REMOTE is for cluster() |
| clickhouse.monitoring.limits | object | `{"max_bytes_to_read":250000000000,"max_concurrent_queries_for_user":20,"max_execution_time":60,"max_memory_usage":10000000000,"max_rows_to_read":1500000000}` | Read caps; a query may lower them but not raise them or set 0 (unlimited) |
| clickhouse.monitoring.networks | list | `["0.0.0.0/0"]` | Networks the monitoring user may log in from |
| clickhouse.monitoring.password | string | `"opikmon"` |  |
| clickhouse.monitoring.port | int | `9363` |  |
| clickhouse.monitoring.service.ports[0].name | string | `"prometheus-metrics"` |  |
| clickhouse.monitoring.service.ports[0].port | int | `80` |  |
| clickhouse.monitoring.service.ports[0].targetPort | int | `9363` |  |
| clickhouse.monitoring.service.type | string | `"ClusterIP"` |  |
| clickhouse.monitoring.serviceMonitor.additionalLabels | object | `{}` |  |
| clickhouse.monitoring.serviceMonitor.annotations | object | `{}` |  |
| clickhouse.monitoring.serviceMonitor.enabled | bool | `false` |  |
| clickhouse.monitoring.serviceMonitor.honorLabels | bool | `false` |  |
| clickhouse.monitoring.serviceMonitor.interval | string | `"60s"` |  |
| clickhouse.monitoring.serviceMonitor.metricRelabelings | list | `[]` |  |
| clickhouse.monitoring.serviceMonitor.namespace | string | `""` |  |
| clickhouse.monitoring.serviceMonitor.podTargetLabels | list | `[]` |  |
| clickhouse.monitoring.serviceMonitor.portName | string | `""` |  |
| clickhouse.monitoring.serviceMonitor.relabelings | list | `[]` |  |
| clickhouse.monitoring.serviceMonitor.scrapeTimeout | string | `"30s"` |  |
| clickhouse.monitoring.settings | object | `{"constraints/read_overflow_mode/const":1,"read_overflow_mode":"throw","readonly":2}` | Profile settings; readonly 2 because Grafana sends per-query settings (log_comment) |
| clickhouse.monitoring.useSecret.enabled | bool | `false` |  |
| clickhouse.monitoring.username | string | `"opikmon"` |  |
| clickhouse.namespaceDomainPattern | string | `""` |  |
| clickhouse.readinessProbe.failureThreshold | int | `30` |  |
| clickhouse.readinessProbe.httpGet.path | string | `"/ping"` |  |
| clickhouse.readinessProbe.httpGet.port | int | `8123` |  |
| clickhouse.readinessProbe.initialDelaySeconds | int | `30` |  |
| clickhouse.readinessProbe.periodSeconds | int | `10` |  |
| clickhouse.readinessProbe.timeoutSeconds | int | `5` |  |
| clickhouse.replicasCount | int | `1` |  |
| clickhouse.securityContext | object | `{"allowPrivilegeEscalation":false}` | securityContext of the clickhouse container. The pod runs as uid 101, and policies against privilege escalation (e.g. Azure AKS Deployment Safeguards) refuse a non-root container unless allowPrivilegeEscalation is set false explicitly. |
| clickhouse.service.serviceTemplate | string | `"clickhouse-cluster-svc-template"` |  |
| clickhouse.serviceAccount.annotations | object | `{}` |  |
| clickhouse.serviceAccount.create | bool | `false` |  |
| clickhouse.serviceAccount.name | string | `""` |  |
| clickhouse.sharding.enabled | bool | `false` |  |
| clickhouse.shardsCount | int | `1` |  |
| clickhouse.storage | string | `"50Gi"` |  |
| clickhouse.templates.podTemplate | string | `"clickhouse-cluster-pod-template"` |  |
| clickhouse.templates.replicaServiceTemplate | string | `"clickhouse-replica-svc-template"` |  |
| clickhouse.templates.serviceTemplate | string | `"clickhouse-cluster-svc-template"` |  |
| clickhouse.templates.volumeClaimTemplate | string | `"storage-vc-template"` |  |
| clickhouse.terminationGracePeriodSeconds | int | `nil` | Pod termination grace period in seconds. Unset keeps the Kubernetes default (30). |
| clickhouse.tieredStorage | object | `{"cold":{"cache":{"maxSize":"214748364800","path":"/var/cache/clickhouse_s3","storage":"200Gi","storageClassName":"","volumeName":"s3-cache-vc-template"},"s3":{"endpoint":"","maxGetRps":1000,"maxPutRps":500,"prefix":"clickhouse-cold/","readOnly":false,"region":"","useEnvironmentCredentials":true}},"coldTierMigration":{"activeDeadlineSeconds":1320,"enabled":true,"image":"alpine/kubectl:1.38.0","nodeSelector":{},"pollTimeoutSeconds":1200,"serviceAccountName":"","tolerations":[]},"enabled":false,"hot":{"keepFreeSpaceBytes":"10737418240"},"ttl":{"activeDeadlineSeconds":600,"enabled":false,"materialize":{"enabled":false},"nodeSelector":{},"resources":{},"tables":[{"moveAfterWeeks":13,"name":"traces_local"}],"tolerations":[]}}` | Tiered storage (hot local disk -> cold S3 with a read-through cache). Renders conf.d/storage.xml (the `tiered_replicated` policy + hot/cold_s3/cold disks) and provisions a per-node EBS cache volume for the S3 cache. This is pure server-side infrastructure: it stays inert until the `tiered_replicated` policy is attached to a table (see `ttl`), so `enabled: false` (default) is a no-op. The S3 <endpoint> is rendered by Helm — ClickHouse macros ({shard}/{replica}) cannot be used because the S3 disk is read at server start, before macros bind. With `backupServer` on, set `backupServer.env.S3_OBJECT_DISK_PATH` (outside `S3_PATH`) before any part reaches cold, or every backup after that fails. |
| clickhouse.zookeeper.host | string | `"opik-zookeeper"` |  |
| component.backend.autoscaling.behavior.scaleDown.policies[0].periodSeconds | int | `60` |  |
| component.backend.autoscaling.behavior.scaleDown.policies[0].type | string | `"Percent"` |  |
| component.backend.autoscaling.behavior.scaleDown.policies[0].value | int | `50` |  |
| component.backend.autoscaling.behavior.scaleDown.stabilizationWindowSeconds | int | `300` |  |
| component.backend.autoscaling.behavior.scaleUp.policies[0].periodSeconds | int | `60` |  |
| component.backend.autoscaling.behavior.scaleUp.policies[0].type | string | `"Pods"` |  |
| component.backend.autoscaling.behavior.scaleUp.policies[0].value | int | `2` |  |
| component.backend.autoscaling.behavior.scaleUp.selectPolicy | string | `"Max"` |  |
| component.backend.autoscaling.behavior.scaleUp.stabilizationWindowSeconds | int | `60` |  |
| component.backend.autoscaling.enabled | bool | `false` |  |
| component.backend.backendConfigMap.enabled | bool | `true` |  |
| component.backend.enabled | bool | `true` |  |
| component.backend.env.AI_LABELS_ENABLED | string | `"false"` |  |
| component.backend.env.AI_LABELS_ENABLED_WORKSPACES | string | `""` |  |
| component.backend.env.AI_LABELS_INFERENCE_URL | string | `""` |  |
| component.backend.env.ANALYTICS_DB_DATABASE_NAME | string | `"opik"` |  |
| component.backend.env.ANALYTICS_DB_HOST | string | `"clickhouse-opik-clickhouse"` |  |
| component.backend.env.ANALYTICS_DB_MIGRATIONS_PASS | string | `"opik"` |  |
| component.backend.env.ANALYTICS_DB_MIGRATIONS_URL | string | `"jdbc:clickhouse://clickhouse-opik-clickhouse:8123"` |  |
| component.backend.env.ANALYTICS_DB_MIGRATIONS_USER | string | `"opik"` |  |
| component.backend.env.ANALYTICS_DB_PASS | string | `"opik"` |  |
| component.backend.env.ANALYTICS_DB_PORT | string | `"8123"` |  |
| component.backend.env.ANALYTICS_DB_PROTOCOL | string | `"HTTP"` |  |
| component.backend.env.ANALYTICS_DB_USERNAME | string | `"opik"` |  |
| component.backend.env.CIPX_TOKEN_VALIDATION_ENABLED | string | `"false"` |  |
| component.backend.env.CIPX_TOKEN_VALIDATION_URL | string | `"http://ai-cost-backend"` |  |
| component.backend.env.JAVA_OPTS | string | `"-Dliquibase.propertySubstitutionEnabled=true -XX:+UseG1GC -XX:MaxRAMPercentage=80.0 -XX:MinRAMPercentage=75"` |  |
| component.backend.env.LLM_MODEL_REGISTRY_DEFAULT_RESOURCE | string | `"llm-models-default.yaml"` |  |
| component.backend.env.LLM_MODEL_REGISTRY_LOCAL_OVERRIDE_PATH | string | `""` |  |
| component.backend.env.LLM_MODEL_REGISTRY_REFRESH_INTERVAL_SECONDS | string | `"300"` |  |
| component.backend.env.LLM_MODEL_REGISTRY_REMOTE_ENABLED | string | `"false"` |  |
| component.backend.env.LLM_MODEL_REGISTRY_REMOTE_URL | string | `""` |  |
| component.backend.env.LLM_PROVIDER_DESTINATION_GUARD | string | `"strict"` |  |
| component.backend.env.LLM_PROVIDER_DESTINATION_GUARD_ALLOWED_CIDRS | string | `""` |  |
| component.backend.env.LLM_PROVIDER_TOKEN_AUTH_DESTINATION_GUARD | string | `"strict"` |  |
| component.backend.env.LLM_PROVIDER_TOKEN_AUTH_DESTINATION_GUARD_ALLOWED_CIDRS | string | `""` |  |
| component.backend.env.LLM_PROVIDER_VIDEO_URL_DESTINATION_GUARD | string | `"strict"` |  |
| component.backend.env.LLM_PROVIDER_VIDEO_URL_DESTINATION_GUARD_ALLOWED_CIDRS | string | `""` |  |
| component.backend.env.OPIK_OTEL_SDK_ENABLED | bool | `false` |  |
| component.backend.env.OTEL_EXPERIMENTAL_EXPORTER_OTLP_RETRY_ENABLED | bool | `true` |  |
| component.backend.env.OTEL_EXPERIMENTAL_RESOURCE_DISABLED_KEYS | string | `"process.command_args"` |  |
| component.backend.env.OTEL_EXPORTER_OTLP_METRICS_DEFAULT_HISTOGRAM_AGGREGATION | string | `"BASE2_EXPONENTIAL_BUCKET_HISTOGRAM"` |  |
| component.backend.env.OTEL_EXPORTER_OTLP_METRICS_TEMPORALITY_PREFERENCE | string | `"delta"` |  |
| component.backend.env.OTEL_PROPAGATORS | string | `"tracecontext,baggage,b3"` |  |
| component.backend.env.OTEL_VERSION | string | `"2.12.0"` |  |
| component.backend.env.PYTHON_EVALUATOR_URL | string | `"http://opik-python-backend:8000"` |  |
| component.backend.env.STATE_DB_DATABASE_NAME | string | `"opik"` |  |
| component.backend.env.STATE_DB_PASS | string | `"opik"` |  |
| component.backend.env.STATE_DB_PROTOCOL | string | `"jdbc:mysql://"` |  |
| component.backend.env.STATE_DB_URL | string | `"opik-mysql:3306/opik?rewriteBatchedStatements=true&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"` |  |
| component.backend.env.STATE_DB_USER | string | `"opik"` |  |
| component.backend.env.UI_DEFAULT_PAGE_SIZE | string | `"100"` |  |
| component.backend.env.WEBHOOK_DESTINATION_GUARD | string | `"strict"` |  |
| component.backend.env.WEBHOOK_DESTINATION_GUARD_ALLOWED_CIDRS | string | `""` |  |
| component.backend.envFrom[0].configMapRef.name | string | `"opik-backend"` |  |
| component.backend.image.pullPolicy | string | `"IfNotPresent"` |  |
| component.backend.image.registry | string | `nil` | Registry for this component only. Defaults to the chart-wide `registry`. Set it when one component is pulled from a different registry. |
| component.backend.image.repository | string | `"opik-backend"` |  |
| component.backend.ingress.annotations | object | `{}` |  |
| component.backend.ingress.enabled | bool | `false` |  |
| component.backend.ingress.hosts | list | `[]` |  |
| component.backend.ingress.ingressClassName | string | `""` |  |
| component.backend.ingress.tls.enabled | bool | `false` |  |
| component.backend.ingress.tls.hosts | list | `[]` |  |
| component.backend.ingress.tls.secretName | string | `""` |  |
| component.backend.livenessProbe.httpGet.httpHeaders[0].name | string | `"Accept"` |  |
| component.backend.livenessProbe.httpGet.httpHeaders[0].value | string | `"application/json"` |  |
| component.backend.livenessProbe.httpGet.path | string | `"/health-check?name=all&type=alive"` |  |
| component.backend.livenessProbe.httpGet.port | int | `8080` |  |
| component.backend.metrics.enabled | bool | `false` |  |
| component.backend.podDisruptionBudget.enabled | bool | `false` |  |
| component.backend.readinessProbe.httpGet.httpHeaders[0].name | string | `"Accept"` |  |
| component.backend.readinessProbe.httpGet.httpHeaders[0].value | string | `"application/json"` |  |
| component.backend.readinessProbe.httpGet.path | string | `"/health-check?name=all&type=ready"` |  |
| component.backend.readinessProbe.httpGet.port | int | `8080` |  |
| component.backend.readinessProbe.initialDelaySeconds | int | `20` |  |
| component.backend.replicaCount | int | `1` |  |
| component.backend.resources.requests.ephemeral-storage | string | `"10Gi"` |  |
| component.backend.run_migration | bool | `true` |  |
| component.backend.run_migration_resources | object | `{}` |  |
| component.backend.service.ports[0].name | string | `"http"` |  |
| component.backend.service.ports[0].port | int | `8080` |  |
| component.backend.service.ports[0].protocol | string | `"TCP"` |  |
| component.backend.service.ports[0].targetPort | int | `8080` |  |
| component.backend.service.ports[1].name | string | `"swagger"` |  |
| component.backend.service.ports[1].port | int | `3003` |  |
| component.backend.service.ports[1].protocol | string | `"TCP"` |  |
| component.backend.service.ports[1].targetPort | int | `3003` |  |
| component.backend.service.type | string | `"ClusterIP"` |  |
| component.backend.serviceAccount.create | bool | `true` |  |
| component.backend.serviceAccount.name | string | `"opik-backend"` |  |
| component.backend.waitForClickhouse.clickhouse.host | string | `"clickhouse-opik-clickhouse"` |  |
| component.backend.waitForClickhouse.clickhouse.port | int | `8123` |  |
| component.backend.waitForClickhouse.clickhouse.protocol | string | `"http"` |  |
| component.backend.waitForClickhouse.image.registry | string | `"docker.io"` |  |
| component.backend.waitForClickhouse.image.repository | string | `"curlimages/curl"` |  |
| component.backend.waitForClickhouse.image.tag | string | `"8.24.0"` |  |
| component.backend.waitForClickhouse.resources | object | `{}` |  |
| component.backend.waitForMysql.enabled | bool | `false` |  |
| component.backend.waitForMysql.image.registry | string | `"docker.io"` |  |
| component.backend.waitForMysql.image.repository | string | `"busybox"` |  |
| component.backend.waitForMysql.image.tag | float | `1.38` |  |
| component.backend.waitForMysql.mysql.host | string | `"opik-mysql"` |  |
| component.backend.waitForMysql.mysql.port | int | `3306` |  |
| component.backend.waitForMysql.resources | object | `{}` |  |
| component.frontend.aiSpendBackend.costApiRootPath | string | `"/cost-api"` |  |
| component.frontend.aiSpendBackend.enabled | bool | `false` |  |
| component.frontend.aiSpendBackend.host | string | `"ai-cost-backend"` |  |
| component.frontend.aiSpendBackend.port | int | `8000` |  |
| component.frontend.autoscaling.behavior.scaleDown.policies[0].periodSeconds | int | `60` |  |
| component.frontend.autoscaling.behavior.scaleDown.policies[0].type | string | `"Percent"` |  |
| component.frontend.autoscaling.behavior.scaleDown.policies[0].value | int | `50` |  |
| component.frontend.autoscaling.behavior.scaleDown.stabilizationWindowSeconds | int | `300` |  |
| component.frontend.autoscaling.behavior.scaleUp.policies[0].periodSeconds | int | `60` |  |
| component.frontend.autoscaling.behavior.scaleUp.policies[0].type | string | `"Pods"` |  |
| component.frontend.autoscaling.behavior.scaleUp.policies[0].value | int | `2` |  |
| component.frontend.autoscaling.behavior.scaleUp.selectPolicy | string | `"Max"` |  |
| component.frontend.autoscaling.behavior.scaleUp.stabilizationWindowSeconds | int | `60` |  |
| component.frontend.autoscaling.enabled | bool | `false` |  |
| component.frontend.awsResolver | bool | `false` |  |
| component.frontend.backendConfigMap.enabled | bool | `false` |  |
| component.frontend.cacheControl[0].pattern | string | `"~assets/.*\\.(js|css)$"` |  |
| component.frontend.cacheControl[0].value | string | `"public, max-age=604800, immutable"` |  |
| component.frontend.cacheControl[1].pattern | string | `"~(images/.*|assets/.*)\\.(jpg|jpeg|png|gif|svg|webp|ico)$"` |  |
| component.frontend.cacheControl[1].value | string | `"public, max-age=2592000"` |  |
| component.frontend.cacheControl[2].pattern | string | `"~assets/.*\\.(woff|woff2|ttf|eot)$"` |  |
| component.frontend.cacheControl[2].value | string | `"public, max-age=2592000"` |  |
| component.frontend.cacheControl[3].pattern | string | `"~assets/.*\\.json$"` |  |
| component.frontend.cacheControl[3].value | string | `"public, max-age=86400"` |  |
| component.frontend.cacheControl[4].pattern | string | `"default"` |  |
| component.frontend.cacheControl[4].value | string | `"no-cache, must-revalidate"` |  |
| component.frontend.contentSecurityPolicy.base-uri[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.child-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.child-src[1] | string | `"https://cdn.comet.com"` |  |
| component.frontend.contentSecurityPolicy.connect-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.connect-src[1] | string | `"ws:"` |  |
| component.frontend.contentSecurityPolicy.connect-src[2] | string | `"wss:"` |  |
| component.frontend.contentSecurityPolicy.connect-src[3] | string | `"https:"` |  |
| component.frontend.contentSecurityPolicy.default-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.font-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.font-src[1] | string | `"data:"` |  |
| component.frontend.contentSecurityPolicy.font-src[2] | string | `"https://fonts.gstatic.com"` |  |
| component.frontend.contentSecurityPolicy.form-action[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.frame-ancestors[0] | string | `"'none'"` |  |
| component.frontend.contentSecurityPolicy.img-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.img-src[1] | string | `"data:"` |  |
| component.frontend.contentSecurityPolicy.img-src[2] | string | `"blob:"` |  |
| component.frontend.contentSecurityPolicy.img-src[3] | string | `"https:"` |  |
| component.frontend.contentSecurityPolicy.img-src[4] | string | `"http:"` |  |
| component.frontend.contentSecurityPolicy.manifest-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.media-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.media-src[1] | string | `"data:"` |  |
| component.frontend.contentSecurityPolicy.media-src[2] | string | `"blob:"` |  |
| component.frontend.contentSecurityPolicy.media-src[3] | string | `"https:"` |  |
| component.frontend.contentSecurityPolicy.media-src[4] | string | `"http:"` |  |
| component.frontend.contentSecurityPolicy.object-src[0] | string | `"'none'"` |  |
| component.frontend.contentSecurityPolicy.script-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.script-src[1] | string | `"'unsafe-inline'"` |  |
| component.frontend.contentSecurityPolicy.script-src[2] | string | `"'unsafe-eval'"` |  |
| component.frontend.contentSecurityPolicy.style-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.style-src[1] | string | `"'unsafe-inline'"` |  |
| component.frontend.contentSecurityPolicy.style-src[2] | string | `"https://fonts.googleapis.com"` |  |
| component.frontend.contentSecurityPolicy.worker-src[0] | string | `"'self'"` |  |
| component.frontend.contentSecurityPolicy.worker-src[1] | string | `"blob:"` |  |
| component.frontend.enabled | bool | `true` |  |
| component.frontend.extraServerHeaders.Permissions-Policy | string | `"accelerometer=(), camera=(), geolocation=(), gyroscope=(), magnetometer=(), microphone=(), payment=(), usb=()"` |  |
| component.frontend.extraServerHeaders.Referrer-Policy | string | `"strict-origin-when-cross-origin"` |  |
| component.frontend.extraServerHeaders.X-Content-Type-Options | string | `"nosniff"` |  |
| component.frontend.extraServerHeaders.X-Frame-Options | string | `"DENY"` |  |
| component.frontend.extraServerHeaders.X-XSS-Protection | string | `"0"` |  |
| component.frontend.hstsEnabled | bool | `false` |  |
| component.frontend.image.pullPolicy | string | `"IfNotPresent"` |  |
| component.frontend.image.registry | string | `nil` | Registry for this component only. Defaults to the chart-wide `registry`. Set it when one component is pulled from a different registry. |
| component.frontend.image.repository | string | `"opik-frontend"` |  |
| component.frontend.ingress.annotations | object | `{}` |  |
| component.frontend.ingress.enabled | bool | `false` |  |
| component.frontend.ingress.hosts | list | `[]` |  |
| component.frontend.ingress.ingressClassName | string | `""` |  |
| component.frontend.ingress.tls.enabled | bool | `false` |  |
| component.frontend.ingress.tls.hosts | list | `[]` |  |
| component.frontend.ingress.tls.secretName | string | `""` |  |
| component.frontend.keepaliveRequests | int | `100` |  |
| component.frontend.keepaliveTimeout | string | `"60s"` |  |
| component.frontend.logFormats | object | `{}` | Custom nginx access log formats (name: format) for NGINX_ACCESS_LOG_FORMAT. They replace the image's logger-json and main. Use $log_request, $log_uri and $log_referer, which mask secret query parameters, rather than $request, $request_uri and $http_referer. |
| component.frontend.maps | list | `[]` |  |
| component.frontend.metrics.enabled | bool | `false` |  |
| component.frontend.podDisruptionBudget.enabled | bool | `false` |  |
| component.frontend.replicaCount | int | `1` |  |
| component.frontend.resources.requests.ephemeral-storage | string | `"10Gi"` |  |
| component.frontend.service.ports[0].name | string | `"http"` |  |
| component.frontend.service.ports[0].port | int | `5173` |  |
| component.frontend.service.ports[0].protocol | string | `"TCP"` |  |
| component.frontend.service.ports[0].targetPort | int | `5173` |  |
| component.frontend.service.type | string | `"ClusterIP"` |  |
| component.frontend.serviceAccount.create | bool | `true` |  |
| component.frontend.serviceAccount.name | string | `"opik-frontend"` |  |
| component.frontend.throttling | object | `{}` |  |
| component.frontend.upstreamConfig | object | `{}` |  |
| component.python-backend.automountServiceAccountToken | bool | `false` |  |
| component.python-backend.autoscaling.behavior.scaleDown.policies[0].periodSeconds | int | `60` |  |
| component.python-backend.autoscaling.behavior.scaleDown.policies[0].type | string | `"Percent"` |  |
| component.python-backend.autoscaling.behavior.scaleDown.policies[0].value | int | `50` |  |
| component.python-backend.autoscaling.behavior.scaleDown.stabilizationWindowSeconds | int | `300` |  |
| component.python-backend.autoscaling.behavior.scaleUp.policies[0].periodSeconds | int | `60` |  |
| component.python-backend.autoscaling.behavior.scaleUp.policies[0].type | string | `"Pods"` |  |
| component.python-backend.autoscaling.behavior.scaleUp.policies[0].value | int | `2` |  |
| component.python-backend.autoscaling.behavior.scaleUp.selectPolicy | string | `"Max"` |  |
| component.python-backend.autoscaling.behavior.scaleUp.stabilizationWindowSeconds | int | `60` |  |
| component.python-backend.autoscaling.enabled | bool | `false` |  |
| component.python-backend.backendConfigMap.enabled | bool | `true` |  |
| component.python-backend.enabled | bool | `true` |  |
| component.python-backend.env.OPIK_REVERSE_PROXY_URL | string | `"http://opik-frontend:5173/api"` |  |
| component.python-backend.env.OPIK_URL_OVERRIDE | string | `"http://opik-backend:8080"` |  |
| component.python-backend.env.OTEL_EXPERIMENTAL_EXPORTER_OTLP_RETRY_ENABLED | bool | `true` |  |
| component.python-backend.env.OTEL_EXPORTER_OTLP_METRICS_TEMPORALITY_PREFERENCE | string | `"cumulative"` |  |
| component.python-backend.env.OTEL_METRIC_EXPORT_INTERVAL | string | `"60000"` |  |
| component.python-backend.env.OTEL_PROPAGATORS | string | `"tracecontext,baggage"` |  |
| component.python-backend.env.OTEL_SERVICE_NAME | string | `"opik-python-backend"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_ALLOW_NETWORK | string | `"false"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_CPU_SHARES | string | `"512"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_DOCKER_HARDENING | string | `"true"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_DOCKER_PIDS_LIMIT | string | `"64"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_DOCKER_TMPFS_SIZE | string | `"16m"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_EXEC_TIMEOUT_IN_SECS | string | `"3"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_IMAGE_NAME | string | `"opik-sandbox-executor-python"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_IMAGE_REGISTRY | string | `"ghcr.io/comet-ml/opik"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_MAX_RESULT_SIZE_IN_BYTES | string | `"67108864"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_MEM_LIMIT | string | `"256m"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_METRICS_INTERVAL_IN_SECONDS | string | `"60"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_PARALLEL_NUM | string | `"5"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_PROCESS_NETWORK_ISOLATION | string | `"true"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_READY_TIMEOUT_SECONDS | string | `"10"` |  |
| component.python-backend.env.PYTHON_CODE_EXECUTOR_STRATEGY | string | `"process"` |  |
| component.python-backend.envFrom[0].configMapRef.name | string | `"opik-python-backend"` |  |
| component.python-backend.image.pullPolicy | string | `"IfNotPresent"` |  |
| component.python-backend.image.registry | string | `nil` | Registry for this component only. Defaults to the chart-wide `registry`. Set it when one component is pulled from a different registry. |
| component.python-backend.image.repository | string | `"opik-python-backend"` |  |
| component.python-backend.ingress.annotations | object | `{}` |  |
| component.python-backend.ingress.enabled | bool | `false` |  |
| component.python-backend.ingress.hosts | list | `[]` |  |
| component.python-backend.ingress.ingressClassName | string | `""` |  |
| component.python-backend.ingress.tls.enabled | bool | `false` |  |
| component.python-backend.ingress.tls.hosts | list | `[]` |  |
| component.python-backend.ingress.tls.secretName | string | `""` |  |
| component.python-backend.lifecycle.preStop.exec.command[0] | string | `"/bin/sh"` |  |
| component.python-backend.lifecycle.preStop.exec.command[1] | string | `"-c"` |  |
| component.python-backend.lifecycle.preStop.exec.command[2] | string | `"sleep 5"` |  |
| component.python-backend.livenessProbe.failureThreshold | int | `3` |  |
| component.python-backend.livenessProbe.httpGet.path | string | `"/health/liveness"` |  |
| component.python-backend.livenessProbe.httpGet.port | int | `8000` |  |
| component.python-backend.livenessProbe.periodSeconds | int | `15` |  |
| component.python-backend.livenessProbe.timeoutSeconds | int | `3` |  |
| component.python-backend.metrics.enabled | bool | `false` |  |
| component.python-backend.networkPolicy.additionalRules | list | `[]` |  |
| component.python-backend.networkPolicy.annotations | object | `{}` |  |
| component.python-backend.networkPolicy.enabled | bool | `false` |  |
| component.python-backend.podDisruptionBudget.enabled | bool | `false` |  |
| component.python-backend.readinessProbe.failureThreshold | int | `3` |  |
| component.python-backend.readinessProbe.httpGet.path | string | `"/health/liveness"` |  |
| component.python-backend.readinessProbe.httpGet.port | int | `8000` |  |
| component.python-backend.readinessProbe.periodSeconds | int | `10` |  |
| component.python-backend.readinessProbe.timeoutSeconds | int | `3` |  |
| component.python-backend.replicaCount | int | `1` |  |
| component.python-backend.secretRefs | list | `[]` |  |
| component.python-backend.securityContext | object | `{"seccompProfile":{"type":"RuntimeDefault"}}` | securityContext of the python-backend containers. The `RuntimeDefault` seccomp profile blocks system calls that code metrics have no use for. With `env.PYTHON_CODE_EXECUTOR_STRATEGY: "docker"` the chart adds `privileged: true`, which the Docker daemon inside the container needs; the default process strategy runs unprivileged. If the strategy comes from `envFrom` or `secretRefs` instead, set `privileged: true` here yourself. |
| component.python-backend.service.ports[0].name | string | `"http"` |  |
| component.python-backend.service.ports[0].port | int | `8000` |  |
| component.python-backend.service.ports[0].protocol | string | `"TCP"` |  |
| component.python-backend.service.ports[0].targetPort | int | `8000` |  |
| component.python-backend.service.type | string | `"ClusterIP"` |  |
| component.python-backend.serviceAccount.create | bool | `true` |  |
| component.python-backend.serviceAccount.name | string | `"opik-python-backend"` |  |
| component.python-backend.startupProbe.failureThreshold | int | `60` |  |
| component.python-backend.startupProbe.httpGet.path | string | `"/health/liveness"` |  |
| component.python-backend.startupProbe.httpGet.port | int | `8000` |  |
| component.python-backend.startupProbe.periodSeconds | int | `5` |  |
| component.python-backend.startupProbe.timeoutSeconds | int | `3` |  |
| component.python-backend.waitForRedis.enabled | bool | `true` |  |
| component.python-backend.waitForRedis.image.registry | string | `"docker.io"` |  |
| component.python-backend.waitForRedis.image.repository | string | `"busybox"` |  |
| component.python-backend.waitForRedis.image.tag | string | `"1.38"` |  |
| component.python-backend.waitForRedis.redis.host | string | `""` |  |
| component.python-backend.waitForRedis.redis.port | int | `6379` |  |
| component.python-backend.waitForRedis.resources | object | `{}` |  |
| databaseAnalytics.coldStorageDiskHealthCheckEnabled | bool | `false` |  |
| databaseAnalytics.uuidV7ValidationAuditOnly | bool | `false` |  |
| databaseAnalytics.uuidV7ValidationEnabled | bool | `false` |  |
| databaseAnalytics.uuidV7ValidationWindow | string | `"24h"` |  |
| databaseAnalyticsDataModel.deletionEventsInsertBatchSize | int | `1000` |  |
| databaseAnalyticsDataModel.spanColumnsNonNullable | bool | `false` |  |
| databaseAnalyticsDataModel.spanDeletionEventsCaptureEnabled | bool | `false` |  |
| databaseAnalyticsDataModel.spanWeeksBackfillEnabled | bool | `false` |  |
| databaseAnalyticsDataModel.spanWeeksReadEnabled | bool | `false` |  |
| databaseAnalyticsDataModel.spansDistributedWrapEnabled | bool | `false` |  |
| databaseAnalyticsDataModel.traceColumnsNonNullable | bool | `false` |  |
| databaseAnalyticsDataModel.traceDeletionEventsCaptureEnabled | bool | `false` |  |
| databaseAnalyticsDataModel.tracesDistributedWrapEnabled | bool | `false` |  |
| demoDataJob.enabled | bool | `true` |  |
| fullnameOverride | string | `""` |  |
| global.argocd | bool | `false` |  |
| global.security.allowInsecureImages | bool | `true` |  |
| global.useHelmHooks | bool | `true` |  |
| localFE | bool | `false` |  |
| localFEAddress | string | `"host.minikube.internal:5174"` |  |
| mcpOAuth.enabled | bool | `false` | Render nginx locations (AS endpoints, consent UI, discovery URL). Turn on together with opik-backend MCP_OAUTH_ENABLED=true and a path-prefix OPIK_BASE_URL (e.g. https://www.comet.com/opik). |
| minio.auth.rootPassword | string | `"LESlrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"` |  |
| minio.auth.rootUser | string | `"THAAIOSFODNN7EXAMPLE"` |  |
| minio.config.browserEnabled | bool | `false` |  |
| minio.defaultBuckets | string | `"public:download"` |  |
| minio.enabled | bool | `true` |  |
| minio.fullnameOverride | string | `"opik-minio"` |  |
| minio.image.imagePullPolicy | string | `"IfNotPresent"` |  |
| minio.image.registry | string | `"docker.io"` |  |
| minio.image.repository | string | `"cloudpirates/image-minio"` |  |
| minio.image.tag | string | `"RELEASE.2025-10-15T17-29-55Z-hardened"` |  |
| minio.persistence.enabled | bool | `true` |  |
| minio.persistence.size | string | `"50Gi"` |  |
| minio.replicaCount | int | `1` |  |
| mysql.auth.rootPassword | string | `"opik"` |  |
| mysql.enabled | bool | `true` |  |
| mysql.fullnameOverride | string | `"opik-mysql"` |  |
| mysql.initdbScripts."createdb.sql" | string | `"CREATE DATABASE IF NOT EXISTS opik DEFAULT CHARACTER SET utf8 DEFAULT COLLATE utf8_general_ci;\nCREATE USER IF NOT EXISTS 'opik'@'%' IDENTIFIED BY 'opik';\nGRANT ALL ON `opik`.* TO 'opik'@'%';\nFLUSH PRIVILEGES;"` |  |
| mysql.primary.dataDir | string | `"/bitnami/mysql/data"` |  |
| mysql.primary.persistence.enabled | bool | `true` |  |
| mysql.primary.persistence.size | string | `"20Gi"` |  |
| nameOverride | string | `"opik"` |  |
| nodeSelector | object | `{}` |  |
| opik-mcp | object | `{"enabled":false,"env":{"OPIK_MCP_ANALYTICS_ENABLED":"true","OPIK_MCP_ANALYTICS_SOURCE":"","OPIK_MCP_AUTH":"none","OPIK_MCP_DEPLOYMENT":"oss-hosted","OPIK_MCP_HTTP_PATH":"/api/v1/mcp","OPIK_MCP_PUBLIC_UI_URL":"","OPIK_MCP_SENTRY_ENABLED":"true","OPIK_URL":"http://opik-backend:8080"},"image":{"tag":"3.0.16"},"resources":{"limits":{"cpu":"1","memory":"512Mi"},"requests":{"cpu":"100m","memory":"256Mi"}},"startupProbe":{"httpGet":{"path":"/health"}}}` | MCP server for coding agents (Claude Code, Cursor), served at <rootPath>/api/v1/mcp with no auth, like the rest of open-source Opik. Opik Cloud and self-hosted Comet run their own OAuth-protected server and keep this off. |
| otlpGrpc.enabled | bool | `false` | Open the OTLP gRPC port on the backend and the frontend, and add it to both Services. Must be a boolean. |
| otlpGrpc.ingress.annotations | object | `{}` | Extra annotations. The chart adds nginx.ingress.kubernetes.io/backend-protocol GRPC and a proxy-body-size equal to component.frontend.clientMaxBodySize; set either key here to override it. |
| otlpGrpc.ingress.enabled | bool | `false` | A separate Ingress for gRPC clients, routed to the frontend's gRPC port. Must be a boolean. ingress-nginx serves gRPC over TLS only, so set tls.secretName (or let your controller provide a default certificate). |
| otlpGrpc.ingress.hosts | list | `[]` | Hostnames gRPC clients connect to, e.g. [otlp.opik.example.com]. |
| otlpGrpc.ingress.ingressClassName | string | `"nginx"` | The default annotations target ingress-nginx; with another controller, set its gRPC annotations instead. |
| otlpGrpc.ingress.tls.hosts | list | `[]` | TLS hosts; defaults to hosts. |
| otlpGrpc.ingress.tls.secretName | string | `""` | Secret holding the TLS certificate for the hosts. |
| otlpGrpc.port | int | `4317` | The gRPC port on the backend and on the frontend nginx, and of both Services. |
| otlpGrpc.readTimeout | string | `"300s"` | nginx grpc_read_timeout: how long the frontend waits between two reads from the backend. 1s to 1h. |
| otlpGrpc.sendTimeout | string | `"300s"` | nginx grpc_send_timeout: how long the frontend waits between two writes to the backend. 1s to 1h. |
| partitionMetrics.enabled | bool | `false` |  |
| partitionMetrics.interval | string | `"5m"` |  |
| partitionMetrics.lwdTables | string | `"traces,spans"` |  |
| partitionMetrics.tieredStorageEnabled | bool | `false` |  |
| partitionMetrics.tieredStorageLogFlushLag | string | `"15s"` |  |
| redis.architecture | string | `"standalone"` |  |
| redis.auth.enabled | bool | `true` |  |
| redis.auth.password | string | `"wFSuJX9nDBdCa25sKZG7bh"` |  |
| redis.config.content | string | `"# Redis Stack configuration\ndir /data\nmaxmemory 105M\nmaxmemory-policy allkeys-lru\n# Redis Stack modules are automatically loaded by the redis-stack-server image\n"` |  |
| redis.enabled | bool | `true` |  |
| redis.fullnameOverride | string | `"opik-redis-master"` |  |
| redis.image.pullPolicy | string | `"IfNotPresent"` |  |
| redis.image.registry | string | `"docker.io"` |  |
| redis.image.repository | string | `"redis/redis-stack-server"` |  |
| redis.image.tag | string | `"7.2.0-v10"` |  |
| redis.metrics.enabled | bool | `false` |  |
| redis.persistence.enabled | bool | `true` |  |
| redis.persistence.size | string | `"8Gi"` |  |
| redis.resources.limits.memory | string | `"1Gi"` |  |
| redis.resources.requests.cpu | string | `"15m"` |  |
| redis.resources.requests.memory | string | `"105M"` |  |
| registry | string | `"ghcr.io/comet-ml/opik"` |  |
| serviceAccount.annotations | object | `{}` |  |
| serviceAccount.create | bool | `false` |  |
| serviceAccount.name | string | `""` |  |
| standalone | bool | `true` |  |
| tolerations | list | `[]` |  |
| topologySpreadConstraints | list | `[]` |  |
| zookeeper.commonLabels."app.kubernetes.io/name" | string | `"zookeeper-opik"` |  |
| zookeeper.enabled | bool | `true` |  |
| zookeeper.extraEnvVars[0].name | string | `"ZK_HEAP_SIZE"` |  |
| zookeeper.extraEnvVars[0].value | string | `"512M"` |  |
| zookeeper.extraEnvVars[1].name | string | `"ZOO_DATA_DIR"` |  |
| zookeeper.extraEnvVars[1].value | string | `"/bitnami/zookeeper/data"` |  |
| zookeeper.fullnameOverride | string | `"opik-zookeeper"` |  |
| zookeeper.headless.publishNotReadyAddresses | bool | `true` |  |
| zookeeper.image.imagePullPolicy | string | `"IfNotPresent"` |  |
| zookeeper.image.registry | string | `"docker.io"` |  |
| zookeeper.image.repository | string | `"zookeeper"` |  |
| zookeeper.image.tag | string | `"3.10.0"` |  |
| zookeeper.persistence.dataDir | string | `"/bitnami/zookeeper/data"` |  |
| zookeeper.persistence.enabled | bool | `true` |  |
| zookeeper.persistence.mountPath | string | `"/bitnami/zookeeper"` |  |
| zookeeper.persistence.size | string | `"50Gi"` |  |
| zookeeper.podDisruptionBudget.enabled | bool | `true` |  |
| zookeeper.replicaCount | int | `1` |  |
| zookeeper.serverIdOffset | int | `1` |  |

----------------------------------------------
Autogenerated from chart metadata using [helm-docs v1.14.2](https://github.com/norwoodj/helm-docs/releases/v1.14.2)
