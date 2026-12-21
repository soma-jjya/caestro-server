#!/usr/bin/env bash
# Run on the OCI host from /opt/peakpic/oci. The here document contains only coupon table DDL.
set -euo pipefail
query() {
  docker compose exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql --default-character-set=utf8mb4 -uroot -rBN peakpic'
}
count_tables() {
  query <<<"SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name IN ('pro_coupons', 'pro_coupon_passes') AND engine = 'InnoDB';"
}

# Hibernate also puts a CHECK on a VARCHAR enum. Never replace an unrecognized constraint.
store_check() {
  query <<<"SELECT tc.constraint_name, cc.check_clause, tc.enforced
      FROM information_schema.table_constraints tc
      JOIN information_schema.check_constraints cc USING (constraint_schema, constraint_name)
      WHERE tc.table_schema=DATABASE() AND tc.table_name='subscriptions' AND tc.constraint_type='CHECK'
      AND LOWER(cc.check_clause) LIKE '%store%';" | python3 -c '
import sys, re
rows = sys.stdin.read().splitlines()
if not rows:
    print("unrestricted")
    sys.exit(0)
if len(rows) != 1:
    sys.exit("Multiple store checks. Review before rollout.")
name, clause, enforced = rows[0].split("\t")
# SHOW metadata preserves the client charset used when the CHECK was created.
clause = clause.replace(chr(92) + chr(39), chr(39)).replace(chr(96), "")
clause = re.sub(r"_(?:utf8mb4|latin1)(?=\x27)", "", clause)
clause = re.sub(r"\s+", "", clause)
match = re.fullmatch(r"\(storein\(([A-Z_,\x27]+)\)\)", clause)
if not match or enforced != "YES":
    sys.exit("Unexpected store constraint. Review before rollout.")
values = match.group(1).split(",")
old = {repr(s) for s in ("GOOGLE_PLAY", "APP_STORE", "MANUAL")}
if len(values) == 4 and set(values) == old | {repr("COUPON")}:
    print("ready")
elif len(values) == 3 and set(values) == old and name == "subscriptions_chk_1":
    print("legacy")
else:
    sys.exit("Unexpected store choices. Review before rollout.")
'
}

prepare_coupons() {
  local tables store check
  tables=$(count_tables)
  store=$(query <<<"SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema = DATABASE()
    AND table_name = 'subscriptions' AND column_name = 'store' AND CHARACTER_MAXIMUM_LENGTH >= 11;")
  [[ "$store" == varchar ]] || { echo 'Unexpected subscriptions.store type. Stopping before rollout.' >&2; exit 1; }
  check=$(store_check)
  if [[ "$tables" == 2 && "$check" != legacy ]]; then
    echo "Coupon tables and subscription store ready."
    return 0
  fi
  echo "Verified subscriptions.store. Creating pre-migration backup."
  # Only the scheduled backup should prune old backups.
  KEEP_DAYS=36500 bash ./backup-db.sh </dev/null
  if [[ "$check" == legacy ]]; then
    # An atomic change to the allowlist only. No subscription or purchase records are rewritten.
    query <<<"SET SESSION lock_wait_timeout=10;
        ALTER TABLE subscriptions DROP CHECK subscriptions_chk_1,
          ADD CONSTRAINT ck_subscriptions_store_coupon CHECK (store IN ('GOOGLE_PLAY','APP_STORE','MANUAL','COUPON'));"
    [[ "$(store_check)" == ready ]] || { echo "Store check did not match." >&2; exit 1; }
    echo "Subscription store check supports coupons."
  fi
  if [[ "$tables" != 2 ]]; then query; fi
  [[ "$(count_tables)" == 2 ]] || { echo 'Coupon tables not ready.' >&2; exit 1; }
  echo 'Coupon schema ready.'
}
