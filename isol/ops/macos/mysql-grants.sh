#!/bin/bash
(
set -eo pipefail

# This script runs once inside the official MySQL entrypoint, after schema files.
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
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_mission.* TO 'isol_api'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_invest.* TO 'isol_api'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON isol_activity.* TO 'isol_api'@'%';
GRANT SELECT ON isol_external.* TO 'isol_api'@'%';
GRANT EXECUTE ON PROCEDURE isol_mission.update_mission_expiration TO 'isol_api'@'%';
GRANT EXECUTE ON PROCEDURE isol_user.generate_serial_num TO 'isol_api'@'%';
GRANT SELECT, INSERT, UPDATE ON isol_external.account TO 'isol_ledger'@'%';
GRANT SELECT, INSERT ON isol_external.account_history TO 'isol_ledger'@'%';
GRANT SELECT, INSERT, UPDATE ON isol_external.isol_account_transfer TO 'isol_ledger'@'%';
GRANT SELECT, INSERT ON isol_external.isol_account_transfer_entry TO 'isol_ledger'@'%';
GRANT SELECT, INSERT ON isol_external.isol_guardian_welcome_credit TO 'isol_ledger'@'%';
SQL
)
