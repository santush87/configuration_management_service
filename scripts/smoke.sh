#!/usr/bin/env bash
# Run only against an idle local Compose project after 'up --wait'.
set -euo pipefail
cd "$(dirname "$0")/.."
mode=${1:-light}
source scripts/compose-checks.sh
[[ $(curl -sS -o /dev/null -w '%{http_code}' "$api") == 401 ]]
curl -fsS "$base/actuator/health/liveness" | jq -e '.status == "UP" and (has("components") | not)' >/dev/null
curl -fsS "$base/actuator/health/readiness" | jq -e '.status == "UP"' >/dev/null
request -fsS "$base/actuator/health" |
  jq -e '.status == "UP" and .components.db.status == "UP" and .components.redis.status == "UP"' >/dev/null
request -fsS "$base/actuator/metrics" | jq -e '.names | index("jvm.memory.used") != null' >/dev/null
request -fsS "$base/actuator/prometheus" | grep 'jvm_memory_used_bytes' >/dev/null
curl -fsSL "$base/swagger-ui.html" | grep -i 'swagger ui' >/dev/null
curl -fsS "$base/v3/api-docs" | jq -e '.paths["/api/configurations/lookup"].get and
    .paths["/api/configurations/page"].get and .components.securitySchemes.bearer and
    .paths["/api/configurations"].post.responses["201"] and
    .paths["/api/configurations/{id}"].put.responses["412"] and
    .paths["/api/outbox/{eventId}/retry"].post.responses["204"]' >/dev/null
[[ $(sql "select count(*) from flyway_schema_history where success and version in ('1','2','3','4')") == 4 ]]
if [[ $mode == full ]]; then
  offset=$(latest)
  [[ "$offset" =~ ^[0-9]+$ ]]
fi

create
[[ $(sql "select version from config_entries where id=$id") == 0 ]]
etag=$(request -fsS -D - -o /dev/null "$api/$id" | awk 'tolower($1)=="etag:" {sub(/\r$/,"",$2); print $2}')
[[ -n "$etag" ]]
[[ $(request -sS -H "If-None-Match: $etag" -o /dev/null -w '%{http_code}' "$api/$id") == 304 ]]
request -fsS "$api/page?application=$app&size=1&sort=id&direction=desc" |
  jq -e --argjson id "$id" '.totalElements == 1 and .content[0].id == $id' >/dev/null
request -fsS "${lookup}feature_x" | check enabled
[[ $(redis TTL "${prefix}feature_x") -gt 0 ]]
hits() { redis INFO stats | awk -F: '/^keyspace_hits:/ {print $2+0}'; }
before=$(hits)
request -fsS "${lookup}feature_x" | check enabled
[[ $(hits) -gt "$before" ]]

request -fsS -X PUT -H "If-Match: $etag" -H 'Content-Type: application/json' \
  -d "$(body feature_x disabled)" "$api/$id" | check disabled
[[ $(redis EXISTS "${prefix}feature_x") == 0 ]]
[[ $(request -sS -H "If-Match: $etag" -X DELETE -o /dev/null -w '%{http_code}' "$api/$id") == 412 ]]
request -fsS "${lookup}feature_x" | check disabled
request -fsS -X PUT -H 'Content-Type: application/json' -d "$(body feature_y disabled)" "$api/$id" | check disabled
[[ $(redis EXISTS "${prefix}feature_x") == 0 ]]
[[ $(request -sS -o /dev/null -w '%{http_code}' "${lookup}feature_x") == 404 ]]
request -fsS "${lookup}feature_y" | check disabled
[[ $(sql "select version from config_entries where id=$id") == 2 ]]
[[ $(request -sS -H 'If-Match: *' -o /dev/null -w '%{http_code}' -X DELETE "$api/$id") == 204 ]]
[[ $(redis EXISTS "${prefix}feature_y") == 0 ]]
[[ $(request -sS -o /dev/null -w '%{http_code}' "$api/$id") == 404 ]]

if [[ $mode == full ]]; then
  consume "$offset" 4 | jq -se --argjson id "$id" '
      all(.[]; .id == $id and (has("configValue") | not) and .schemaVersion == 1 and (.eventId | type == "string"))
      and map(.eventType) == ["CREATED","UPDATED","UPDATED","DELETED"]
      and map(.configKey) == ["feature_x","feature_x","feature_y","feature_y"]
      and map(.version) == [0,1,2,2]
      and (map(.eventId) | unique | length) == 4
      and (map(.eventSequence) == (map(.eventSequence) | unique))' >/dev/null
  published() { [[ $(sql "select count(*) from configuration_outbox where aggregate_id=$id and publication_status='PUBLISHED'") == 4 ]]; }
  wait_for published
else
  [[ $(sql "select count(*) from configuration_outbox where aggregate_id=$id") == 0 ]]
fi
echo "Verified $mode lifecycle for configuration $id."
