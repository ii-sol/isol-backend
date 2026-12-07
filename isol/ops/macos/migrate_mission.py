import argparse
import json
import os
from pathlib import Path
import re
import subprocess


def env_entries(contents):
    return dict(re.findall(r"^[ \t]*(?:export[ \t]+)?([A-Za-z_][A-Za-z_0-9]*)[ \t]*=[ \t]*(.*)$", contents, re.M))


def deployment_secret(entries, name):
    entry = os.environ.get(name, entries.get(name, ""))
    match = re.fullmatch(r"(?P<quote>['\"]?)(?P<secret>[0-9a-f]{48,})(?P=quote)(?:[ \t]+#.*)?\s*", entry)
    if match is None:
        raise ValueError(f"Missing or invalid {name} in the deployment environment.")
    return match.group("secret")


def run_step(compose, description, command, script):
    result = subprocess.run([*compose, "exec", "-T", *command], input=script, text=True,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)
    if result.returncode:
        raise ValueError(f"{description} failed with exit code {result.returncode}.")


def main():
    parser = argparse.ArgumentParser(description="Apply additive iSOL mission storage setup to running databases.")
    parser.add_argument("--destination", type=Path, default=Path(__file__).resolve().parent)
    parser.add_argument("--docker-context", default="colima-isol")
    parser.add_argument("--project-name")
    access = parser.add_mutually_exclusive_group()
    access.add_argument("--exclusive", action="store_true", help="Remove role API mission access after cutover.")
    access.add_argument("--legacy-writes", action="store_true", help="Restore role API access for a legacy rollback.")
    args = parser.parse_args()
    deployment = args.destination.expanduser().resolve()
    env = deployment / ".env"
    compose = ["docker", "--context", args.docker_context, "compose", "--project-directory", str(deployment),
               "--env-file", str(env), "-f", str(deployment / "compose.yaml")]
    if args.project_name:
        compose.extend(("--project-name", args.project_name))

    try:
        mysql_init = deployment / "mysql-init"
        grants = (mysql_init / "20-grants.sh").read_text()
        grant_command = ("mysql", "bash", "-c", grants, "mission-grants")
        if args.exclusive:
            run_step(compose, "Remove role API mission access", (*grant_command, "--exclusive"), "")
            print("Role API mission access removed.")
            return
        if args.legacy_writes:
            run_step(compose, "Restore legacy role API mission access", (*grant_command, "--legacy-writes"), "")
            print("Legacy role API mission access restored.")
            return

        entries = env_entries(env.read_text())
        mysql_password = deployment_secret(entries, "MYSQL_MISSION_PASSWORD")
        mongo_password = deployment_secret(entries, "MONGO_MISSION_PASSWORD")
        schema = (mysql_init / "15-mission.sql").read_text()
        mongo_init = (deployment / "mongo-init.js").read_text()
        run_step(compose, "Mission SQL schema", (
            "mysql", "sh", "-ec", 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql --protocol=socket --user=root',
        ), schema)
        run_step(compose, "Mission MySQL grants and credential verification", (*grant_command, "--mission-only"),
                 mysql_password + "\n")
        run_step(compose, "Mission MongoDB grants and credential verification", (
            "mongo", "mongosh", "--quiet", "mongodb://127.0.0.1:27017", "--file", "/dev/stdin",
        ), f"const isolMissionMigrationPassword = {json.dumps(mongo_password)};\n{mongo_init}")
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")

    print("Mission storage and scoped credentials are ready.")


if __name__ == "__main__":
    main()
