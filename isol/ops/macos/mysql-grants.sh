#!/bin/bash
(
set -eo pipefail

apply_mission_grants() {
    local password=$1
    shift
    if [[ ! "$password" =~ ^[0-9a-f]{48,}$ ]]; then
        echo 'Invalid mission database credential.' >&2
        return 1
    fi

    "$@" <<SQL
CREATE USER IF NOT EXISTS 'isol_mission'@'%' IDENTIFIED BY '$password';
GRANT SELECT, INSERT, UPDATE ON isol_mission.mission TO 'isol_mission'@'%';
GRANT SELECT, INSERT, UPDATE ON isol_mission.mission_outbox TO 'isol_mission'@'%';
GRANT SELECT, INSERT, UPDATE ON isol_mission.mission_reward TO 'isol_mission'@'%';
GRANT EXECUTE ON PROCEDURE isol_mission.update_mission_expiration TO 'isol_mission'@'%';
GRANT SELECT (serial_num, name) ON isol_user.child TO 'isol_mission'@'%';
GRANT SELECT (serial_num) ON isol_user.parents TO 'isol_mission'@'%';
GRANT SELECT (parents_sn, child_sn) ON isol_user.family TO 'isol_mission'@'%';
GRANT EXECUTE ON PROCEDURE isol_user.apply_mission_score_grant TO 'isol_mission'@'%';
SQL
}

grant_legacy_mission_access() {
    "$@" <<'SQL'
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_mission.mission TO 'isol_api'@'%';
GRANT EXECUTE ON PROCEDURE isol_mission.update_mission_expiration TO 'isol_api'@'%';
SQL
}

case ${1:-} in
    --mission-only)
        IFS= read -r mission_password
        MYSQL_PWD="$MYSQL_ROOT_PASSWORD" apply_mission_grants "$mission_password" mysql --protocol=socket --user=root
        MYSQL_PWD="$mission_password" mysql --protocol=socket --user=isol_mission \
            -Nse 'SELECT 1 FROM isol_mission.mission_reward LIMIT 1' >/dev/null
        exit 0
        ;;
    --exclusive)
        MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket --user=root <<'SQL'
REVOKE IF EXISTS SELECT, INSERT, UPDATE, DELETE ON isol_mission.* FROM 'isol_api'@'%';
REVOKE IF EXISTS SELECT, INSERT, UPDATE, DELETE ON isol_mission.mission FROM 'isol_api'@'%';
REVOKE IF EXISTS EXECUTE ON PROCEDURE isol_mission.update_mission_expiration FROM 'isol_api'@'%';
SQL
        exit 0
        ;;
    --legacy-writes)
        MYSQL_PWD="$MYSQL_ROOT_PASSWORD" grant_legacy_mission_access mysql --protocol=socket --user=root
        exit 0
        ;;
esac

# The official MySQL entrypoint sources this after the schema files on first boot.
for password in "$MYSQL_API_PASSWORD" "$MYSQL_LEDGER_PASSWORD"; do
    if [[ ! "$password" =~ ^[0-9a-f]{48,}$ ]]; then
        exit 1
    fi
done

docker_process_sql <<SQL
CREATE USER 'isol_api'@'%' IDENTIFIED BY '$MYSQL_API_PASSWORD';
CREATE USER 'isol_ledger'@'%' IDENTIFIED BY '$MYSQL_LEDGER_PASSWORD';
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_user.* TO 'isol_api'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_allowance.* TO 'isol_api'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_loan.* TO 'isol_api'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_invest.* TO 'isol_api'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_activity.* TO 'isol_api'@'%';
GRANT SELECT ON isol_external.* TO 'isol_api'@'%';
GRANT EXECUTE ON PROCEDURE isol_user.generate_serial_num TO 'isol_api'@'%';
GRANT SELECT, INSERT, UPDATE ON isol_external.account TO 'isol_ledger'@'%';
GRANT SELECT, INSERT ON isol_external.account_history TO 'isol_ledger'@'%';
GRANT SELECT, INSERT, UPDATE ON isol_external.isol_account_transfer TO 'isol_ledger'@'%';
GRANT SELECT, INSERT ON isol_external.isol_account_transfer_entry TO 'isol_ledger'@'%';
GRANT SELECT, INSERT ON isol_external.isol_guardian_welcome_credit TO 'isol_ledger'@'%';
SQL
grant_legacy_mission_access docker_process_sql

if [[ -n ${MYSQL_MISSION_PASSWORD:-} ]]; then
    apply_mission_grants "$MYSQL_MISSION_PASSWORD" docker_process_sql
fi
)
