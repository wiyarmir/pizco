#!/bin/zsh
# bounded wait for CI worker: every 60s up to 60 min
for i in $(seq 0 60); do
  if ! pgrep -f Runner.Worker >/dev/null; then echo "idle check $(date -u +%FT%TZ): no Runner.Worker (waited ${i} min)"; exit 0; fi
  echo "Runner.Worker active at $(date -u +%FT%TZ), waiting"; sleep 60
done
echo "worker still active after 60 min"; exit 1
