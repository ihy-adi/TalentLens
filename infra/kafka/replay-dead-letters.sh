#!/usr/bin/env bash
# Puts messages from a dead-letter topic back on their topic, once the cause of the failure is fixed:
#
#   docker compose exec kafka bash /scripts/replay-dead-letters.sh ats.application
#
# Each message is replayed once; running the script again continues after the last one. Every service that
# reads the topic sees the message again, and those that already handled it skip it by its event ID.
# A message that still fails comes back to the dead-letter topic.
set -euo pipefail

TOPIC="${1:?usage: replay-dead-letters.sh <topic>}"
BOOTSTRAP="${KAFKA_BOOTSTRAP_SERVERS:-localhost:29092}"
BIN=/opt/kafka/bin
FILE="$(mktemp)"
trap 'rm -f "$FILE"' EXIT

# Reads until nothing arrived for 10 seconds, which the consumer reports as a timeout.
"$BIN/kafka-console-consumer.sh" --bootstrap-server "$BOOTSTRAP" --topic "$TOPIC.DLT" \
  --group "replay-$TOPIC" --from-beginning --timeout-ms 10000 \
  --formatter-property print.key=true --formatter-property key.separator=$'\t' > "$FILE" 2> /dev/null || true

COUNT="$(wc -l < "$FILE" | tr -d ' ')"
if [ "$COUNT" -gt 0 ]; then
  "$BIN/kafka-console-producer.sh" --bootstrap-server "$BOOTSTRAP" --topic "$TOPIC" \
    --reader-property parse.key=true --reader-property key.separator=$'\t' < "$FILE"
fi
echo "Replayed $COUNT message(s) from $TOPIC.DLT to $TOPIC"
