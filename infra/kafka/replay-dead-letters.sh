#!/usr/bin/env bash
# Puts messages from a dead-letter topic back on their topic, once the cause of the failure is fixed:
#
#   docker compose exec kafka bash /scripts/replay-dead-letters.sh ats.application
#
# Each message is replayed once; running the script again continues after the last one. Every service that
# reads the topic sees the message again, and those that already handled it skip it by its event ID.
# A message that still fails comes back to the dead-letter topic.
#
# The position is saved only after Kafka confirmed every message. If something goes wrong before that, the
# next run sends them again, which is harmless.
set -euo pipefail

TOPIC="${1:?usage: replay-dead-letters.sh <topic>}"
BOOTSTRAP="${KAFKA_BOOTSTRAP_SERVERS:-localhost:29092}"
BIN=/opt/kafka/bin
GROUP="replay-$TOPIC"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# Fails with a message when Kafka is unreachable or the topic does not exist.
"$BIN/kafka-topics.sh" --bootstrap-server "$BOOTSTRAP" --describe --topic "$TOPIC.DLT" > /dev/null

# Reads until nothing arrived for 10 seconds. The consumer reports that as an error, so its closing line
# shows whether it worked.
"$BIN/kafka-console-consumer.sh" --bootstrap-server "$BOOTSTRAP" --topic "$TOPIC.DLT" --group "$GROUP" \
  --from-beginning --timeout-ms 10000 --command-property enable.auto.commit=false \
  --formatter-property print.partition=true --formatter-property print.offset=true \
  --formatter-property print.key=true --formatter-property key.separator=$'\t' \
  > "$WORK/read" 2> "$WORK/errors" || true
if ! grep -q "Processed a total of" "$WORK/errors"; then
  cat "$WORK/errors" >&2
  exit 1
fi

COUNT="$(wc -l < "$WORK/read" | tr -d ' ')"
if [ "$COUNT" -gt 0 ]; then
  # Lines are "Partition:0<tab>Offset:5<tab>key<tab>message".
  cut -f 3- "$WORK/read" | "$BIN/kafka-console-producer.sh" --bootstrap-server "$BOOTSTRAP" --topic "$TOPIC" \
    --sync --reader-property parse.key=true --reader-property key.separator=$'\t'
  cut -f 1,2 "$WORK/read" | tr -d 'A-Za-z:' | sort -n -k1,1 -k2,2 \
    | awk '{ last[$1] = $2 } END { for (p in last) print p, last[p] + 1 }' \
    | while read -r partition next; do
        "$BIN/kafka-consumer-groups.sh" --bootstrap-server "$BOOTSTRAP" --group "$GROUP" \
          --topic "$TOPIC.DLT:$partition" --reset-offsets --to-offset "$next" --execute < /dev/null > /dev/null
      done
fi
echo "Replayed $COUNT message(s) from $TOPIC.DLT to $TOPIC"
