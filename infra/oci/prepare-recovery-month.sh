#!/usr/bin/env bash
# One-time enrollment. Never start the month on deploy, login, or an old app's /me request.
set -euo pipefail
recovery_query() {
  docker compose exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql --default-character-set=utf8mb4 -uroot -rBN peakpic'
}
prepare_recovery_month() {
  local present initialized=0
  present=$(recovery_query <<<"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
    AND table_name='pose_recovery_month' AND engine='InnoDB';")
  if [[ "$present" == 1 ]]; then
    initialized=$(recovery_query <<<"SELECT EXISTS(SELECT 1 FROM pose_recovery_month);")
  fi
  if [[ "$initialized" == 0 ]]; then
    KEEP_DAYS=36500 bash ./backup-db.sh </dev/null
    recovery_query
  fi
  recovery_query <<<"SELECT CONCAT('Recovery snapshot: ', COUNT(*), ' accounts, ',
      COUNT(store_subscription_id), ' store reservations, ', COUNT(opened_at_ms), ' opened, ',
      COUNT(ends_at_ms), ' dated') FROM pose_recovery_month;"
}

prepare_recovery_renewal() {
  local present
  present=$(recovery_query <<<"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
    AND table_name='pose_recovery_renewal' AND engine='InnoDB';")
  if [[ "$present" == 0 ]]; then
    KEEP_DAYS=36500 bash ./backup-db.sh </dev/null
    recovery_query
  fi
  recovery_query <<<"SELECT CONCAT('Store recovery records: ', COUNT(*)) FROM pose_recovery_renewal;"
}
