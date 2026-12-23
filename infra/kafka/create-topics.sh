#!/usr/bin/env bash
# Creates every topic (and its dead-letter topic) up front instead of relying on auto-creation.
# Keep in sync with com.talentlens.common.events.Topics.
set -euo pipefail

BOOTSTRAP="${KAFKA_BOOTSTRAP_SERVERS:-kafka:29092}"
PARTITIONS="${KAFKA_TOPIC_PARTITIONS:-3}"
TOPICS_BIN=/opt/kafka/bin/kafka-topics.sh

TOPICS=(
  ats.job
  ats.candidate
  ats.application
  resume.resume
  matching.score
  evaluation.interview
  evaluation.scorecard
)

for topic in "${TOPICS[@]}"; do
  for name in "$topic" "$topic.DLT"; do
    "$TOPICS_BIN" --bootstrap-server "$BOOTSTRAP" --create --if-not-exists \
      --topic "$name" --partitions "$PARTITIONS" --replication-factor 1
  done
done

"$TOPICS_BIN" --bootstrap-server "$BOOTSTRAP" --list
