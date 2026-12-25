#!/usr/bin/env bash
# This test deliberately interrupts dependencies in a dedicated, disposable full stack.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "${COMPOSE_PROJECT_NAME:-}" == cms-check-?* ]] || { echo "Use a fresh cms-check-* project" >&2; exit 2; }
mode=full
source scripts/compose-checks.sh
[[ $(dc exec -T app printenv OUTBOX_MAX_ATTEMPTS) == 2 ]]
for service in app postgres kafka redis; do
  cid=$(dc ps -q "$service")
  [[ $(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' "$cid") == "$COMPOSE_PROJECT_NAME" ]]
  [[ $(docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' "$cid") -ef . ]]
done
[[ $(sql "select count(*) from config_entries") == 0 ]]
[[ $(sql "select count(*) from configuration_outbox where publication_status <> 'PUBLISHED'") == 0 ]]
offset=$(latest)
[[ "$offset" =~ ^[0-9]+$ ]]
restore() { dc start kafka redis >/dev/null; }
trap restore EXIT
dc stop kafka
create
request -fsS "$api/$id" | check enabled
where="aggregate_id=$id and event_type='CREATED'"
event=$(sql "select event_id from configuration_outbox where $where")
[[ "$event" =~ ^[a-f0-9-]{36}$ ]]
attempted() { [[ $(sql "select attempt_count from configuration_outbox where $where") -ge 1 ]]; }
wait_for attempted
dc restart --no-deps app
ready() { curl -fs "$base/actuator/health/readiness" | jq -e '.status=="UP"' >/dev/null; }
wait_for ready
failed() { [[ $(sql "select publication_status from configuration_outbox where $where") == FAILED ]]; }
wait_for failed
request -fsS "$api/$id" | check enabled
dc start kafka
broker_ready() { [[ $(docker inspect -f '{{.State.Health.Status}}' "$(dc ps -q kafka)") == healthy ]]; }
wait_for broker_ready
topic_ready() { [[ $(latest) == "$offset" ]]; }
wait_for topic_ready
request -fsS -X DELETE "$api/$id"
[[ $(sql "select publication_status from configuration_outbox where aggregate_id=$id and event_type='DELETED'") == PENDING ]]
[[ $(request -sS -X POST -o /dev/null -w '%{http_code}' "$base/api/outbox/$event/retry") == 204 ]]
consume "$offset" 2 | jq -se --arg event "$event" --argjson id "$id" '
  map(.eventType) == ["CREATED","DELETED"] and .[0].eventId == $event
  and .[0].eventSequence < .[1].eventSequence and all(.[]; .id == $id and .version == 0 and (has("configValue")|not))' >/dev/null
published() { [[ $(sql "select count(*) from configuration_outbox where aggregate_id=$id and publication_status='PUBLISHED'") == 2 ]]; }
wait_for published
echo "Recovered CREATED before DELETED for configuration $id after restart."

create
request -fsS "${lookup}feature_x" | check enabled
[[ $(redis EXISTS "${prefix}feature_x") == 1 ]]
dc stop redis
request -fsS -X PUT -H 'Content-Type: application/json' -d "$(body feature_x updated)" "$api/$id" | check updated
request -fsS "${lookup}feature_x" | check updated
dc start redis
invalidated() { [[ $(redis EXISTS "${prefix}feature_x") == 0 ]]; }
wait_for invalidated
request -fsS "${lookup}feature_x" | check updated
request -fsS -X DELETE "$api/$id"
trap - EXIT
echo "Verified Redis fallback and eviction recovery for configuration $id."
