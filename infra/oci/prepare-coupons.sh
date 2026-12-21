#!/usr/bin/env bash
# Run on the OCI host from /opt/peakpic/oci, receiving only the additive SQL on stdin.
set -euo pipefail
query() {
  docker compose exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot -BN peakpic'
}
count_tables() {
  query <<<"SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name IN ('pro_coupons', 'pro_coupon_passes') AND engine = 'InnoDB';"
}

prepare_coupons() {
  tables=$(count_tables)
  if [[ "$tables" == 2 ]]; then
    echo "Coupon tables already exist."
    exit 0
  fi
  store=$(query <<<"SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema = DATABASE()
    AND table_name = 'subscriptions' AND column_name = 'store' AND CHARACTER_MAXIMUM_LENGTH >= 11;")
  [[ "$store" == varchar ]] || { echo 'Unexpected subscriptions.store type. Stopping before rollout.' >&2; exit 1; }
  echo "Verified subscriptions.store. Creating pre-migration backup."
  # Only the scheduled backup should prune old backups.
  KEEP_DAYS=36500 bash ./backup-db.sh </dev/null
  query
  [[ "$(count_tables)" == 2 ]] || { echo 'Coupon tables not ready.' >&2; exit 1; }
  echo 'Coupon schema ready.'
}
