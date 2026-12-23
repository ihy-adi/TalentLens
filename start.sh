#!/usr/bin/env bash
# Starts TalentLens. Needs only Docker. The first run builds everything and takes several minutes.
set -euo pipefail
cd "$(dirname "$0")"

if [ ! -f .env ]; then
  echo "Creating .env with random passwords..."
  random() { od -An -N16 -tx1 /dev/urandom | tr -d ' \n'; }
  umask 077
  while IFS= read -r line; do
    case "$line" in
      *=replace-me*) echo "${line%%=*}=$(random)" ;;
      *) echo "$line" ;;
    esac
  done < .env.example > .env.new
  mv .env.new .env
fi

docker compose --profile apps up -d --build --wait

cat <<'TEXT'

TalentLens is running.

  Walk through the app   docker compose run --rm demo
  API documentation      http://localhost:8081/swagger-ui.html (8082, 8083 and 8084 for the other services)
  Demo password          TALENTLENS_DEMO_PASSWORD in .env; users are listed in README.md
  Stop, keep the data    docker compose --profile apps stop
TEXT
