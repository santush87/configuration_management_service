# Shared by the authenticated checks. Callers select a mode before sourcing this file.
compose=(docker compose -f compose.yaml)
case "$mode" in
  light) kafka_enabled=false ;;
  full) kafka_enabled=true; compose+=(-f compose.kafka.yaml) ;;
  *) echo "Expected light or full" >&2; exit 2 ;;
esac
dc() { "${compose[@]}" "$@"; }
redis() { dc exec -T redis redis-cli --raw "$@"; }
sql() { dc exec -T postgres psql -X -v ON_ERROR_STOP=1 -At -U config_user -d configdb -c "$1"; }

# Refuse a different checkout or mode before sending any writes.
container=$(dc ps -q app)
[[ -n "$container" ]] || { echo "No running app in this project" >&2; exit 1; }
directory=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' "$container")
if [[ ! "$directory" -ef . || $(dc exec -T app printenv KAFKA_ENABLED) != "$kafka_enabled" ]]; then
  echo "Compose checkout or Kafka mode mismatch" >&2
  exit 1
fi
[[ $(dc exec -T app printenv SPRING_PROFILES_ACTIVE) == local ]]
address=$(dc port app 18081)
[[ "$address" == 127.0.0.1:* ]]
base="http://$address"
api="$base/api/configurations"
admin=$(dc exec -T app printenv APP_SECURITY_ADMIN)
request() {
  printf 'Authorization: Bearer %s\n' "$admin" | curl -H @- "$@"
}
latest() {
  dc exec -T kafka /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server kafka:9092 \
    --topic config-updates --time latest | awk -F: '$2 == 0 {print $3}'
}
consume() {
  dc exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:9092 \
    --topic config-updates --partition 0 --offset "$1" --max-messages "$2" --timeout-ms 30000 \
    --property print.key=true | awk -F '\t' -v id="$id" '$1 == id {print $2}'
}
wait_for() {
  local deadline=$((SECONDS + 90))
  until "$@"; do
    if (( SECONDS >= deadline )); then echo "Timed out waiting for $1" >&2; return 1; fi
    sleep 1
  done
}

app="billing-$(openssl rand -hex 6)"
body() {
  jq -nc --arg app "$app" --arg key "$1" --arg value "$2" \
    '{application:$app,environment:"dev",configKey:$key,configValue:$value}'
}
lookup="$api/lookup?application=$app&environment=dev&key="
prefix="cms:lookup:v2:$app:dev:"
create() {
  id=$(request -fsS -H 'Content-Type: application/json' -d "$(body feature_x enabled)" "$api" | jq -er '.id')
  [[ "$id" =~ ^[1-9][0-9]*$ ]]
}
check() {
  jq -e --argjson id "$id" --arg value "$1" '.id == $id and .configValue == $value' >/dev/null
}
