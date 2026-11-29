#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
COMPOSE_FILE="$ROOT_DIR/docker-compose.phase0.yml"
PROJECT="phase0-${UID:-$(id -u)}-$$"
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/sanitas-phase0.XXXXXX")"
PIDS=()
PHASE0_COMPOSE_STARTED=0

fail() {
    printf 'Phase 0 demo failed: %s\n' "$*" >&2
    exit 1
}

cleanup() {
    local result=$?
    trap - EXIT INT TERM
    for pid in "${PIDS[@]}"; do
        kill "$pid" 2>/dev/null || true
    done
    for pid in "${PIDS[@]}"; do
        wait "$pid" 2>/dev/null || true
    done
    if [[ "$PHASE0_COMPOSE_STARTED" == 1 ]]; then
        if ! docker compose --project-name "$PROJECT" --file "$COMPOSE_FILE" down --remove-orphans; then
            printf 'Phase 0 cleanup could not remove project %s\n' "$PROJECT" >&2
            result=1
        fi
    fi
    rm -rf "$WORK_DIR"
    exit "$result"
}
trap cleanup EXIT

for command in docker java python3 curl ss; do
    command -v "$command" >/dev/null 2>&1 || fail "required command not found: $command"
done
docker info >/dev/null 2>&1 || fail "Docker daemon is unavailable"
docker compose version >/dev/null 2>&1 || fail "Docker Compose v2 is required"
java_version="$(java -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p' | head -n 1)"
[[ "$java_version" == 17 ]] || fail "Java 17 is required (found ${java_version:-unknown})"

free_port() {
    python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1]); s.close()'
}

export PHASE0_KAFKA_PORT="$(free_port)"
export PHASE0_REDIS_PORT="$(free_port)"
export PHASE0_BOOKING_DB_PORT="$(free_port)"
export PHASE0_CARER_DB_PORT="$(free_port)"
export PHASE0_BOOKING_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
export PHASE0_CARER_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"

PHASE0_COMPOSE_STARTED=1
docker compose --project-name "$PROJECT" --file "$COMPOSE_FILE" up -d

for mapping in \
    "kafka 9092" \
    "redis 6379" \
    "postgres-booking 5432" \
    "postgres-carer 5432"; do
    read -r service container_port <<<"$mapping"
    binding="$(docker compose --project-name "$PROJECT" --file "$COMPOSE_FILE" port "$service" "$container_port")"
    [[ "$binding" == 127.0.0.1:* ]] || fail "$service is not bound to loopback: $binding"
done

wait_for_tcp() {
    local port=$1
    local name=$2
    local attempt
    for attempt in $(seq 1 60); do
        if python3 -c 'import socket,sys; s=socket.socket(); s.settimeout(1); s.connect(("127.0.0.1", int(sys.argv[1]))); s.close()' "$port" >/dev/null 2>&1; then
            return 0
        fi
        sleep 1
    done
    fail "$name did not become available"
}

wait_for_http() {
    local url=$1
    local name=$2
    local attempt
    for attempt in $(seq 1 120); do
        if curl --silent --show-error --fail --max-time 2 "$url" >/dev/null 2>&1; then
            return 0
        fi
        sleep 1
    done
    fail "$name health endpoint did not become ready"
}

verify_loopback_listener() {
    local port=$1
    local name=$2
    local addresses
    addresses="$(ss -ltnH "sport = :$port" | awk '{print $4}')"
    [[ -n "$addresses" ]] || fail "$name has no listening socket on port $port"
    while IFS= read -r address; do
        case "$address" in
            "127.0.0.1:$port"|"[::1]:$port") ;;
            *) fail "$name is listening beyond loopback: $address" ;;
        esac
    done <<<"$addresses"
}

wait_for_tcp "$PHASE0_KAFKA_PORT" Kafka
wait_for_tcp "$PHASE0_REDIS_PORT" Redis
wait_for_tcp "$PHASE0_BOOKING_DB_PORT" booking-database
wait_for_tcp "$PHASE0_CARER_DB_PORT" carer-database

(
    cd "$ROOT_DIR"
    ./gradlew bootJar
)

USED_PORTS=("$PHASE0_KAFKA_PORT" "$PHASE0_REDIS_PORT" "$PHASE0_BOOKING_DB_PORT" "$PHASE0_CARER_DB_PORT")
next_port() {
    local port
    local used
    while true; do
        port="$(free_port)"
        for used in "${USED_PORTS[@]}"; do
            [[ "$port" == "$used" ]] && continue 2
        done
        break
    done
    USED_PORTS+=("$port")
    NEXT_PORT="$port"
}

next_port
BOOKING_PORT="$NEXT_PORT"
next_port
CARER_PORT="$NEXT_PORT"
next_port
VIEW_PORT="$NEXT_PORT"
next_port
READ_PORT="$NEXT_PORT"
next_port
ORCHESTRATION_PORT="$NEXT_PORT"

start_service() {
    local module=$1
    local port=$2
    shift 2
    local -a environment=("SERVER_ADDRESS=127.0.0.1" "SERVER_PORT=$port")
    local -a application_args=()
    local jar
    while (($#)) && [[ "$1" != "--" ]]; do
        environment+=("$1")
        shift
    done
    if (($#)); then
        shift
        application_args=("$@")
    fi
    jar="$(find "$ROOT_DIR/$module/build/libs" -maxdepth 1 -type f -name "$module-*.jar" ! -name '*-plain.jar' -print -quit)"
    [[ -n "$jar" ]] || fail "boot jar not found for $module"
    (
        cd "$ROOT_DIR"
        env "${environment[@]}" java -jar "$jar" "${application_args[@]}"
    ) >"$WORK_DIR/$module.log" 2>&1 &
    PIDS+=("$!")
}

start_service booking-service "$BOOKING_PORT" \
    SPRING_DATASOURCE_URL="jdbc:postgresql://127.0.0.1:$PHASE0_BOOKING_DB_PORT/booking_db" \
    SPRING_DATASOURCE_USERNAME=phase0_booking \
    SPRING_DATASOURCE_PASSWORD="$PHASE0_BOOKING_PASSWORD" \
    SPRING_KAFKA_BOOTSTRAP_SERVERS="127.0.0.1:$PHASE0_KAFKA_PORT" \
    -- --spring.application.name=booking-service
start_service carer-service "$CARER_PORT" \
    SPRING_DATASOURCE_URL="jdbc:postgresql://127.0.0.1:$PHASE0_CARER_DB_PORT/carer_db" \
    SPRING_DATASOURCE_USERNAME=phase0_carer \
    SPRING_DATASOURCE_PASSWORD="$PHASE0_CARER_PASSWORD" \
    SPRING_KAFKA_BOOTSTRAP_SERVERS="127.0.0.1:$PHASE0_KAFKA_PORT" \
    -- --spring.application.name=carer-service
start_service view-maintenance-service "$VIEW_PORT" \
    SPRING_KAFKA_BOOTSTRAP_SERVERS="127.0.0.1:$PHASE0_KAFKA_PORT" \
    -- "--spring.data.redis.host=127.0.0.1" \
    "--spring.data.redis.port=$PHASE0_REDIS_PORT" \
    "--spring.kafka.consumer.group-id=$PROJECT"
start_service read-api-service "$READ_PORT" -- \
    "--spring.data.redis.host=127.0.0.1" \
    "--spring.data.redis.port=$PHASE0_REDIS_PORT"
start_service booking-orchestration-service "$ORCHESTRATION_PORT" -- \
    "--services.booking-service.base-url=http://127.0.0.1:$BOOKING_PORT" \
    "--services.carer-service.base-url=http://127.0.0.1:$CARER_PORT"

wait_for_http "http://127.0.0.1:$BOOKING_PORT/actuator/health" booking-service
wait_for_http "http://127.0.0.1:$CARER_PORT/actuator/health" carer-service
wait_for_http "http://127.0.0.1:$VIEW_PORT/actuator/health" view-maintenance-service
wait_for_http "http://127.0.0.1:$READ_PORT/api/read/health" read-api-service
wait_for_http "http://127.0.0.1:$ORCHESTRATION_PORT/api/booking-orchestration/health" booking-orchestration-service

verify_loopback_listener "$BOOKING_PORT" booking-service
verify_loopback_listener "$CARER_PORT" carer-service
verify_loopback_listener "$VIEW_PORT" view-maintenance-service
verify_loopback_listener "$READ_PORT" read-api-service
verify_loopback_listener "$ORCHESTRATION_PORT" booking-orchestration-service

python3 "$ROOT_DIR/scripts/phase0-scenario.py" \
    --booking-url "http://127.0.0.1:$BOOKING_PORT" \
    --carer-url "http://127.0.0.1:$CARER_PORT" \
    --read-url "http://127.0.0.1:$READ_PORT" \
    --orchestration-url "http://127.0.0.1:$ORCHESTRATION_PORT"
