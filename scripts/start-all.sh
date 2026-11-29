#!/usr/bin/env bash
# Starts the whole backend locally from the built jars (Linux/macOS; works with the stock bash 3.2 on macOS).
#
#   docker compose up -d mysql kafka redis          # infrastructure first
#   (cd Supply-Chain-Management-With-Springboot-main && mvn -q package -DskipTests)
#   scripts/start-all.sh                            # logs + pids in ./.run/
#   scripts/stop-all.sh
#
# Configuration comes from the project-root .env file (copy .env.example); every service reads it on start-up.
# Real environment variables (DB_HOST, KAFKA_BOOTSTRAP_SERVERS, ...) override it. Windows: scripts/start-all.ps1.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# services resolve .env relative to their working directory
cd "$ROOT"
if [[ ! -f "$ROOT/.env" && -z "${JWT_SECRET:-}" ]]; then
  echo "No configuration found: copy .env.example to .env in $ROOT and fill in the values." >&2
  exit 1
fi
BE="$ROOT/Supply-Chain-Management-With-Springboot-main"
RUN_DIR="${RUN_DIR:-$ROOT/.run}"
JAVA_OPTS="${JAVA_OPTS:--Xms64m -Xmx384m -XX:+UseSerialGC -XX:TieredStopAtLevel=1}"
mkdir -p "$RUN_DIR"

SERVICES=(user-service product-service inventory-service order-service recommendation-service
          procurement-service warehouse-service shipment-service billing-service notification-service)
# The port of a service is read from its own configuration (server.port=${PORT:<port>}),
# so this script keeps no port list of its own.
port_of() {
  local resources="$BE/$1/src/main/resources" file port=""
  for file in "$resources/application.properties" "$resources/application.yml"; do
    if [[ -z "$port" && -f "$file" ]]; then
      port="$(grep -oE '\$\{PORT:[0-9]+\}' "$file" | head -n 1 | grep -oE '[0-9]+' || true)"
    fi
  done
  if [[ -z "$port" ]]; then
    echo "cannot find the port of $1 (expected server.port=\${PORT:<port>} in its configuration)" >&2
    return 1
  fi
  echo "$port"
}

start() {
  local svc="$1" jar="$BE/$1/target/$1-0.0.1-SNAPSHOT.jar" port
  port="$(port_of "$svc")"
  [[ -f "$jar" ]] || { echo "missing $jar - build first (mvn package -DskipTests)"; exit 1; }
  if (echo > "/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    echo "port $port already in use - skipping $svc"; return
  fi
  # copy the jar so rebuilding while running does not break the process
  cp "$jar" "$RUN_DIR/$svc.jar"
  # shellcheck disable=SC2086
  nohup java $JAVA_OPTS -jar "$RUN_DIR/$svc.jar" > "$RUN_DIR/$svc.log" 2>&1 &
  echo $! > "$RUN_DIR/$svc.pid"
  echo "started $svc (pid $!, port $port)"
}

wait_healthy() {
  local svc="$1" url i
  url="http://localhost:$(port_of "$1")/actuator/health"
  for i in $(seq 1 90); do
    if curl -fs "$url" 2>/dev/null | grep -q '"UP"'; then echo "  $svc is UP"; return 0; fi
    sleep 2
  done
  echo "  $svc did not become healthy - see $RUN_DIR/$svc.log"; return 1
}

start eureka-server
wait_healthy eureka-server
for svc in "${SERVICES[@]}"; do start "$svc"; done
for svc in "${SERVICES[@]}"; do wait_healthy "$svc" || true; done
start api-gateway
wait_healthy api-gateway
echo "Waiting for Eureka registrations to propagate to the gateway..."
sleep 20
echo "All started. Gateway: http://localhost:$(port_of api-gateway)  Eureka: http://localhost:$(port_of eureka-server)  Logs: $RUN_DIR"
