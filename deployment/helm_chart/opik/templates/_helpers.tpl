{{/*
Expand the name of the chart.
*/}}
{{- define "opik.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Create a default fully qualified app name.
We truncate at 63 chars because some Kubernetes name fields are limited to this (by the DNS naming spec).
If release name contains chart name it will be used as a full name.
*/}}
{{- define "opik.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default .Chart.Name .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{/*
Create chart name and version as used by the chart label.
*/}}
{{- define "opik.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Common labels
*/}}
{{- define "opik.labels" -}}
{{ include "opik.selectorLabels" . }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{- define "opik.clickhouse.labels" -}}
{{ include "opik.clickhouse.selectorLabels" . }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}
{{/*
Selector labels
*/}}
{{- define "opik.selectorLabels" -}}
app.kubernetes.io/name: {{ include "opik.name" $ }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}
{{- define "opik.clickhouse.selectorLabels" -}}
app.kubernetes.io/name: {{ include "opik.name" $ }}
app.kubernetes.io/instance: {{ .Release.Name }}
component: clickhouse
# app.kubernetes.io/component: clickhouse
{{- end }}

{{/*
ClickHouse LWD-reclaim merge settings (conf.d/merge_tree.xml), from clickhouse.forceMerge.
*/}}
{{- define "opik.clickhouse.mergeTreeXml" -}}
{{- $fm := .Values.clickhouse.forceMerge -}}
{{- /* A malformed value would render 0, which ClickHouse reads as "off", so fail instead. */ -}}
{{- range $key, $min := dict "minAgeSeconds" 1 "maxBytesToMergeAtMaxSpaceInPool" 1 "numberOfFreeEntriesInPoolToLowerMaxSizeOfMerge" 0 -}}
{{- $v := get $fm $key -}}
{{- if not (or (kindIs "float64" $v) (kindIs "int" $v) (kindIs "int64" $v)) -}}
{{- fail (printf "clickhouse.forceMerge.%s must be a number, got %v" $key $v) -}}
{{- end -}}
{{- if or (ne (float64 $v) (float64 (int64 $v))) (lt (int64 $v) (int64 $min)) -}}
{{- fail (printf "clickhouse.forceMerge.%s must be an integer >= %d, got %v" $key $min $v) -}}
{{- end -}}
{{- end -}}
{{- if not (kindIs "bool" $fm.onPartitionOnly) -}}
{{- fail (printf "clickhouse.forceMerge.onPartitionOnly must be true or false, got %v" $fm.onPartitionOnly) -}}
{{- end -}}
<clickhouse>
  <merge_tree>
    <max_bytes_to_merge_at_max_space_in_pool>{{ int64 $fm.maxBytesToMergeAtMaxSpaceInPool }}</max_bytes_to_merge_at_max_space_in_pool>
    <min_age_to_force_merge_seconds>{{ int64 $fm.minAgeSeconds }}</min_age_to_force_merge_seconds>
    <min_age_to_force_merge_on_partition_only>{{ ternary 1 0 $fm.onPartitionOnly }}</min_age_to_force_merge_on_partition_only>
    <number_of_free_entries_in_pool_to_lower_max_size_of_merge>{{ int64 $fm.numberOfFreeEntriesInPoolToLowerMaxSizeOfMerge }}</number_of_free_entries_in_pool_to_lower_max_size_of_merge>
  </merge_tree>
</clickhouse>
{{- end }}

{{/*
ClickHouse tiered-storage server config (conf.d/storage.xml).

Renders the hot -> cold storage policy per Section 5.3 of the Hyperscale plan.
Helm renders a concrete <endpoint>; ClickHouse macros ({shard}/{replica})
cannot be used here because the S3 disk is read at server start, before macros
bind. Inert until a later, environment-gated migration attaches the
`tiered_replicated` policy to a table.
*/}}
{{- define "opik.clickhouse.storageXml" -}}
{{- $ts := .Values.clickhouse.tieredStorage -}}
{{- $s3 := $ts.cold.s3 -}}
{{- $vn := $ts.cold.cache.volumeName -}}
{{- if not (regexMatch "^[a-z]([a-z0-9-]{0,61}[a-z0-9])?$" $vn) -}}
{{- fail (printf "clickhouse.tieredStorage.cold.cache.volumeName %q must be a DNS label (<=63 chars, lowercase alphanumeric or '-', start with a letter, end alphanumeric)" $vn) -}}
{{- end -}}
{{- if not $s3.endpoint -}}
{{- fail "clickhouse.tieredStorage.cold.s3.endpoint must be set to the cold bucket's S3 URL when tiered storage is enabled" -}}
{{- end -}}
{{- /* Without it, clickhouse-backup fails every backup once a part reaches cold. envFrom can't be inspected, so it is trusted. */ -}}
{{- $bs := .Values.clickhouse.backupServer -}}
{{- $objectDiskPathKey := "S3_OBJECT_DISK_PATH" -}}
{{- if and $bs.enabled (not $bs.envFrom) (not (get ($bs.env | default dict) $objectDiskPathKey)) -}}
{{- fail (printf "clickhouse.backupServer.env.%s must be set (outside S3_PATH) when tiered storage and backupServer are both enabled, or every backup fails once a part reaches cold" $objectDiskPathKey) -}}
{{- end -}}
{{- $endpoint := printf "%s/%s/" (trimSuffix "/" $s3.endpoint) (trimSuffix "/" (trimPrefix "/" $s3.prefix)) -}}
<clickhouse>
  <storage_configuration>
    <disks>
      <!-- Hot tier is ClickHouse's built-in `default` disk (the main data path).
           CH 26.x rejects a custom local disk whose <path> equals the server
           data path, so we tune keep_free_space_bytes on `default` directly
           rather than defining a separate <hot> disk. -->
      <default>
        <keep_free_space_bytes>{{ $ts.hot.keepFreeSpaceBytes }}</keep_free_space_bytes>
      </default>
      <cold_s3>
        <type>s3</type>
        <endpoint>{{ $endpoint }}</endpoint>
        {{- if $s3.readOnly }}
        <read_only>true</read_only>
        {{- end }}
        {{- if $s3.useEnvironmentCredentials }}
        <use_environment_credentials>true</use_environment_credentials>
        {{- end }}
        {{- if $s3.region }}
        <region>{{ $s3.region }}</region>
        {{- end }}
        <s3_max_get_rps>{{ $s3.maxGetRps }}</s3_max_get_rps>
        <s3_max_put_rps>{{ $s3.maxPutRps }}</s3_max_put_rps>
      </cold_s3>
      <cold>
        <type>cache</type>
        <disk>cold_s3</disk>
        <path>{{ $ts.cold.cache.path }}/</path>
        <max_size>{{ $ts.cold.cache.maxSize }}</max_size>
        <cache_on_write_operations>0</cache_on_write_operations>
      </cold>
    </disks>
    <policies>
      <tiered_replicated>
        <volumes>
          <!-- Named `default`, not `hot`: ClickHouse rejects a policy switch unless the new
               policy carries a volume of the same name as the old one ("New storage policy
               shall contain volumes of the old storage policy", BAD_ARGUMENTS). Every table
               starts on the built-in `default` policy, whose volume is `default`, so naming
               this one anything else makes the policy unattachable to any existing table. -->
          <default>
            <disk>default</disk>
          </default>
          <cold>
            <disk>cold</disk>
          </cold>
        </volumes>
      </tiered_replicated>
    </policies>
  </storage_configuration>
</clickhouse>
{{- end }}

{{/*
{{- end }}
{{/*
Create the name of the service account to use
*/}}
{{- define "opik.serviceAccountName" -}}
{{- if .Values.serviceAccount.create }}
{{- default (include "opik.fullname" .) .Values.serviceAccount.name }}
{{- else }}
{{- default "default" .Values.serviceAccount.name }}
{{- end }}
{{- end }}
{{/*
Create the name of the service account to use
*/}}
{{- define "clickhouse.serviceAccountName" -}}
{{- if .Values.clickhouse.serviceAccount.create }}
{{- default (include "opik.fullname" .) .Values.clickhouse.serviceAccount.name }}
{{- else }}
{{- default "default" (include "opik.serviceAccountName" .) }}
{{- end }}
{{- end }}
{{/*
Create the name of the service account to use
*/}}
{{- define "clickhouse.backup.serviceAccountName" -}}
{{- if .Values.clickhouse.backup.serviceAccount.create }}
{{- default (include "clickhouse.serviceAccountName" .) .Values.clickhouse.backup.serviceAccount.name }}
{{- else }}
{{- default "default" (include "clickhouse.serviceAccountName" .) }}
{{- end }}
{{- end }}
{{/*
Create the name of the service account to use
*/}}
{{- define "service.serviceAccountName" -}}
{{- if .serviceAccount.create }}
{{- default ( cat .serviceName "-sa" | nospace ) .serviceAccount.name }}
{{- else }}
{{- default "default" .serviceAccount.name }}
{{- end }}
{{- end }}
{{/*
Generate Content-Security-Policy header value from CSP configuration
Usage: {{ include "opik.cspHeaderValue" .Values.component.frontend.contentSecurityPolicy }}
Returns: "default-src 'self'; script-src 'self' 'unsafe-inline'"
Note: Directives are sorted alphabetically to ensure deterministic output
*/}}
{{- define "opik.cspHeaderValue" -}}
{{- if . -}}
{{-   $cspParts := list -}}
{{-   $cspMap := . -}}
{{-   $sortedKeys := keys . | sortAlpha -}}
{{-   range $sortedKeys -}}
{{-     $directive := . -}}
{{-     $sources := index $cspMap $directive -}}
{{-     $cspParts = append $cspParts (printf "%s %s" $directive (join " " $sources)) -}}
{{-   end -}}
{{-   join "; " $cspParts -}}
{{- end -}}
{{- end -}}

{{/*
Renders a container probe (liveness / readiness / startup) from a probe spec.
Supports two shapes for the same spec:
  1. Simplified path/port: BOTH `path` and `port` must be set. The remaining
     probe fields (timeoutSeconds, periodSeconds, initialDelaySeconds,
     successThreshold, failureThreshold) are each honored if the caller sets
     them, otherwise fall back to defaults (2 / 10 / 0 / 1 / 2). This is a
     common case for HTTP probes.
     (Setting only one of `path`/`port` is a misconfiguration — provide both,
     or use a full probe spec below.)
  2. Full definition: any other spec is emitted verbatim, so values.yaml can
     define httpGet/exec/tcpSocket plus any probe timing fields directly.
Usage:
{{- include "opik.probe" $value.livenessProbe | nindent 12 }}
*/}}
{{- define "opik.probe" -}}
{{- if and .path .port }}
{{- /* Backward compatibility: simplified path/port definition */}}
httpGet:
  path: {{ .path }}
  port: {{ .port }}
  httpHeaders:
    - name: Accept
      value: application/json
timeoutSeconds: {{ .timeoutSeconds | default 2 }}
periodSeconds: {{ .periodSeconds | default 10 }}
initialDelaySeconds: {{ .initialDelaySeconds | default 0 }}
successThreshold: {{ .successThreshold | default 1 }}
failureThreshold: {{ .failureThreshold | default 2 }}
{{- else }}
{{- /* Full probe definition from values.yaml */}}
{{- toYaml . }}
{{- end }}
{{- end -}}

{{/*
Renders a value that contains template perhaps with scope if the scope is present.
Usage:
{{ include "common.tplvalues.render" (dict "value" .Values.path.to.value "context" $) }}
*/}}
{{- define "common.tplvalues.render" -}}
{{- $value := typeIs "string" .value | ternary .value (.value | toYaml) }}
{{- if contains "{{" (toJson .value) }}
  {{- if .scope }}
      {{- tpl (cat "{{- with $.RelativeScope -}}" $value "{{- end }}") (merge (dict "RelativeScope" .scope) .context) }}
  {{- else }}
    {{- tpl $value .context }}
  {{- end }}
{{- else }}
    {{- $value }}
{{- end }}
{{- end -}}

{{/*
ALERTS_EVENTBRIDGE_* backend env from alerts.awsEventBridge, as a YAML map; empty when disabled.
Validates like the backend's startup checks, so a bad value fails the render instead of crash-looping
the pod. REGION is left out when empty so the backend resolves it from the ARN or the pod's region.
*/}}
{{- define "opik.alerts.awsEventBridgeEnv" -}}
{{- $eb := (.Values.alerts | default dict).awsEventBridge | default dict -}}
{{- $env := dict -}}
{{- if $eb.enabled -}}
{{- if not (kindIs "bool" $eb.enabled) -}}
{{- fail (printf "alerts.awsEventBridge.enabled must be true or false, got %v" $eb.enabled) -}}
{{- end -}}
{{- $bus := required "alerts.awsEventBridge.eventBus is required when alerts.awsEventBridge.enabled is true" $eb.eventBus | toString -}}
{{- $regionPattern := "[a-z]{2,4}(-[a-z]+)+-[0-9]+" -}}
{{- $namePattern := "[.\\-_A-Za-z0-9]{1,256}" -}}
{{- $arnPattern := printf "^arn:aws[a-z-]*:events:(%s):[0-9]{12}:event-bus/%s$" $regionPattern $namePattern -}}
{{- $isArn := regexMatch $arnPattern $bus -}}
{{- /* Custom bus names can't contain '/'; only partner buses can, and they aren't PutEvents targets. */ -}}
{{- if not (or $isArn (regexMatch (printf "^%s$" $namePattern) $bus)) -}}
{{- fail (printf "alerts.awsEventBridge.eventBus must be a bus name or an event-bus ARN, got %q" $bus) -}}
{{- end -}}
{{- $_ := set $env "ALERTS_EVENTBRIDGE_ENABLED" "true" -}}
{{- $_ := set $env "ALERTS_EVENTBRIDGE_EVENT_BUS" $bus -}}
{{- with $eb.region -}}
{{- $region := toString . -}}
{{- if not (regexMatch (printf "^%s$" $regionPattern) $region) -}}
{{- fail (printf "alerts.awsEventBridge.region must be an AWS region such as us-east-1, got %q" $region) -}}
{{- end -}}
{{- if and $isArn (ne $region (index (splitList ":" $bus) 3)) -}}
{{- fail (printf "alerts.awsEventBridge.region %q does not match the region of eventBus %q" $region $bus) -}}
{{- end -}}
{{- $_ := set $env "ALERTS_EVENTBRIDGE_REGION" $region -}}
{{- end -}}
{{- end -}}
{{- toYaml $env -}}
{{- end }}

{{/*
"true" when the clickhouse-backup sidecar gets its own ClickHouse user; fails on values that would clash with it.
*/}}
{{- define "opik.clickhouse.backupUser.enabled" -}}
{{- $bs := .Values.clickhouse.backupServer -}}
{{- $bu := $bs.dedicatedUser | default dict -}}
{{- if not (kindIs "bool" (default false $bu.enabled)) -}}
{{- fail "clickhouse.backupServer.dedicatedUser.enabled must be true or false" -}}
{{- end -}}
{{- if and $bu.enabled (not $bs.enabled) -}}
{{- fail "clickhouse.backupServer.dedicatedUser.enabled needs clickhouse.backupServer.enabled; the user is the backup sidecar's login" -}}
{{- end -}}
{{- if $bu.enabled -}}
{{- if not (regexMatch "^[A-Za-z_][A-Za-z0-9_]*$" (toString $bu.username)) -}}
{{- fail "clickhouse.backupServer.dedicatedUser.username must be a plain identifier" -}}
{{- end -}}
{{- if has $bu.username (list "default" .Values.clickhouse.adminUser.username .Values.clickhouse.monitoring.username) -}}
{{- fail (printf "clickhouse.backupServer.dedicatedUser.username %q is another user's name" $bu.username) -}}
{{- end -}}
{{- range .Values.clickhouse.additionalUsers -}}
{{- if eq .username $bu.username -}}
{{- fail (printf "clickhouse.additionalUsers also defines %q; remove it, clickhouse.backupServer.dedicatedUser renders that user" $bu.username) -}}
{{- end -}}
{{- end -}}
{{- range $name := list "CLICKHOUSE_USERNAME" "CLICKHOUSE_PASSWORD" -}}
{{- if hasKey ($bs.env | default dict) $name -}}
{{- fail (printf "clickhouse.backupServer.env.%s is set by clickhouse.backupServer.dedicatedUser; remove it" $name) -}}
{{- end -}}
{{- end -}}
{{- if and (not .Values.clickhouse.adminUser.useSecret.enabled) (not $bu.password) -}}
{{- fail "clickhouse.backupServer.dedicatedUser.password is required unless clickhouse.adminUser.useSecret.enabled" -}}
{{- end -}}
{{- if and .Values.clickhouse.adminUser.useSecret.enabled $bu.password -}}
{{- fail "clickhouse.backupServer.dedicatedUser.password is unused while clickhouse.adminUser.useSecret.enabled; the password comes from the Secret" -}}
{{- end -}}
true
{{- end -}}
{{- end -}}

{{/*
The Secret reference of a user that follows clickhouse.adminUser.useSecret: its own secretname and password_key,
defaulting to the admin Secret and <username>_pass. YAML, for fromYaml.
*/}}
{{- define "opik.clickhouse.adminSecretRef" -}}
secretname: {{ .user.secretname | default .context.Values.clickhouse.adminUser.secretname | quote }}
password_key: {{ .user.password_key | default (printf "%s_pass" .user.username) | quote }}
{{- end -}}

{{/*
One ClickHouse user's <user>/<setting> entries. Keys: context, name, networks; secret {secretname, password_key},
or password when the key is present (nil renders null); optional profile, settings, grants. extraGrants join the
grants after their empty check, so conditional lists can't satisfy it. what and role name the user in errors.
*/}}
{{- define "opik.clickhouse.user" -}}
{{- $name := .name -}}
{{- if .secret }}
{{ $name }}/k8s_secret_password: {{ include "opik.name" .context }}-{{ .secret.secretname }}/{{ .secret.password_key }}
{{- else if hasKey . "password" }}
{{ $name }}/password: {{ .password | quote }}
{{- end }}
{{- with .profile }}
{{ $name }}/profile: {{ . }}
{{- end }}
{{- range $key, $value := .settings }}
{{ $name }}/{{ $key }}: {{ $value }}
{{- end }}
{{- if not .networks }}
{{- fail (printf "%s.networks is empty; list the networks the %s user may log in from" .what .role) }}
{{- end }}
{{ $name }}/networks/ip:
{{- toYaml .networks | nindent 2 }}
{{- if hasKey . "grants" }}
{{- if not .grants }}
{{- fail (printf "%s.grants and additionalGrants are both empty; a users.xml user without grants holds every privilege" .what) }}
{{- end }}
{{ $name }}/grants/query:
{{- include "opik.clickhouse.renderGrants" (dict "grants" (concat .grants (.extraGrants | default list)) "what" .what "context" .context) | nindent 2 }}
{{- end }}
{{- end -}}

{{/*
A grant list rendered with tpl. A grant whose templated database name rendered empty is refused here.
*/}}
{{- define "opik.clickhouse.renderGrants" -}}
{{- $out := include "common.tplvalues.render" (dict "value" .grants "context" .context) -}}
{{- range fromYamlArray $out -}}
{{- if regexMatch "(?i)\\sON\\s+\\." (toString .) -}}
{{- fail (printf "%s: %q names no database; check what its template renders" $.what .) -}}
{{- end -}}
{{- end -}}
{{- $out -}}
{{- end -}}

{{/*
"true" when the OTLP gRPC endpoint is on; empty otherwise. Fails on a non-boolean switch (the string "false" is
truthy) or a bad port, and on OTLP_GRPC_* keys in component.backend.env, which would contradict the switch.
*/}}
{{- define "opik.otlpGrpc.enabled" -}}
{{- $g := .Values.otlpGrpc | default dict -}}
{{- /* Typed before any default: default turns 0, "" and other empty values into false */ -}}
{{- if not (or (kindIs "invalid" $g.enabled) (kindIs "bool" $g.enabled)) -}}
{{- fail (printf "otlpGrpc.enabled must be true or false, got %v" $g.enabled) -}}
{{- end -}}
{{- $ingressEnabled := ($g.ingress | default dict).enabled -}}
{{- if not (or (kindIs "invalid" $ingressEnabled) (kindIs "bool" $ingressEnabled)) -}}
{{- fail (printf "otlpGrpc.ingress.enabled must be true or false, got %v" $g.ingress.enabled) -}}
{{- end -}}
{{- range list "OTLP_GRPC_ENABLED" "OTLP_GRPC_PORT" -}}
{{- if hasKey ($.Values.component.backend.env | default dict) . -}}
{{- fail (printf "component.backend.env.%s is set by otlpGrpc.*; remove it" .) -}}
{{- end -}}
{{- end -}}
{{- if $g.enabled -}}
{{- $p := $g.port -}}
{{- if not (and (or (kindIs "float64" $p) (kindIs "int" $p) (kindIs "int64" $p)) (eq (float64 $p) (float64 (int $p))) (ge (int $p) 1) (le (int $p) 65535)) -}}
{{- fail (printf "otlpGrpc.port must be an integer from 1 to 65535, got %v" $p) -}}
{{- end -}}
{{- range $name := list "backend" "frontend" -}}
{{- range ((index $.Values.component $name).service | default dict).ports -}}
{{- if or (eq (int .port) (int $p)) (eq (int .targetPort) (int $p)) -}}
{{- fail (printf "otlpGrpc.port %v is already the %s %s port; pick another" $p $name .name) -}}
{{- end -}}
{{- end -}}
{{- end -}}
{{- /* nginx refuses a bad duration at startup, which would take the whole frontend down */ -}}
{{- range $key := list "readTimeout" "sendTimeout" -}}
{{- /* An explicit value is checked as given: default would turn 0 or "" into 300s */ -}}
{{- $t := "300s" -}}
{{- if hasKey $g $key -}}
{{- $t = toString (index $g $key) -}}
{{- end -}}
{{- $seconds := 0 -}}
{{- if regexMatch "^[1-9][0-9]*[smh]$" $t -}}
{{- $unit := substr (sub (len $t) 1 | int) (len $t) $t -}}
{{- $seconds = mul (atoi (trimSuffix $unit $t)) (get (dict "s" 1 "m" 60 "h" 3600) $unit) -}}
{{- end -}}
{{- if or (lt (int $seconds) 1) (gt (int $seconds) 3600) -}}
{{- fail (printf "otlpGrpc.%s must be a duration from 1s to 1h, such as 300s, 5m or 1h, got %v" $key (index $g $key)) -}}
{{- end -}}
{{- end -}}
true
{{- end -}}
{{- end }}

{{/*
The backend env the otlpGrpc switch sets, as YAML name: value, for the backend ConfigMap and, without it, the container env.
*/}}
{{- define "opik.otlpGrpc.env" -}}
{{- if include "opik.otlpGrpc.enabled" . -}}
OTLP_GRPC_ENABLED: "true"
OTLP_GRPC_PORT: {{ int .Values.otlpGrpc.port | quote }}
{{- else -}}
OTLP_GRPC_ENABLED: "false"
{{- end -}}
{{- end }}
