import argparse
import base64
from datetime import datetime
import os
from pathlib import Path
import secrets
import shutil
import tempfile
from zoneinfo import ZoneInfo


def replace_file(source, destination):
    destination = Path(destination)
    with tempfile.NamedTemporaryFile(dir=destination.parent, delete=False) as output:
        temporary = Path(output.name)
    try:
        shutil.copy2(source, temporary)
        os.replace(temporary, destination)
    finally:
        temporary.unlink(missing_ok=True)
    return destination


def main():
    from ledger_tls import prepare_ledger_tls

    parser = argparse.ArgumentParser(description="Prepare an iSOL deployment directory on this Mac.")
    parser.add_argument("--destination", type=Path, required=True)
    parser.add_argument("--child-dist", type=Path, required=True)
    parser.add_argument("--parent-dist", type=Path, required=True)
    args = parser.parse_args()
    deployment = Path(__file__).resolve().parent
    project = deployment.parents[1]
    target = args.destination.expanduser().resolve()
    modules = ("server-child", "server-parent", "server-ledger", "server-market")
    jars = {name: sorted((project / name / "build/libs").glob(f"{name}-*.jar")) for name in modules}
    for name, files in jars.items():
        files[:] = [file for file in files if not file.name.endswith("-plain.jar")]
        if len(files) != 1:
            parser.error(f"Build exactly one executable JAR for {name} first.")
    for role, dist in (("child", args.child_dist), ("parent", args.parent_dist)):
        index = dist / "index.html"
        if not index.is_file() or f'/{role}/assets/' not in index.read_text():
            parser.error(f"Build {role} with base /{role}/ first.")

    target.mkdir(parents=True, exist_ok=True)
    prepare_ledger_tls(target)
    config = target / ".env"
    if not config.exists():
        secret_names = ("MYSQL_ROOT_PASSWORD", "MYSQL_API_PASSWORD", "MYSQL_LEDGER_PASSWORD",
                        "MONGO_ROOT_PASSWORD", "MONGO_API_PASSWORD", "ISOL_ACCOUNT_SERVICE_KEY",
                        "ISOL_MARKET_SERVICE_KEY")
        config.touch(mode=0o600, exist_ok=False)
        values = {key: secrets.token_hex(32) for key in secret_names}
        values["JWT_SECRET_KEY"] = base64.b64encode(secrets.token_bytes(32)).decode()
        values["ISOL_MONTHLY_ALLOWANCE_CUTOVER"] = datetime.now(ZoneInfo("Asia/Seoul")).strftime("%Y-%m-%dT%H:%M:%S")
        config.write_text("".join(f"{key}={value}\n" for key, value in values.items()) + "TUNNEL_TOKEN=\n")

    for filename in ("compose.yaml", "Caddyfile", "mongo-init.js", "start.sh"):
        replace_file(deployment / filename, target / filename)
    init = target / "mysql-init"
    init.mkdir(exist_ok=True)
    replace_file(deployment / "baseline.sql", init / "00-baseline.sql")
    migrations = project / "server-common/src/main/resources/db"
    databases = {"account": "external", "activity": "activity", "allowance": "allowance",
                 "loan": "loan", "simulation": "invest"}
    with (init / "10-features.sql").open("w") as output:
        for feature, database in databases.items():
            output.write(f"USE isol_{database};\n")
            for migration in sorted((migrations / feature).glob("V*.sql")):
                output.write(migration.read_text() + "\n")
    replace_file(deployment / "mysql-grants.sh", init / "20-grants.sh")
    for name in ("jars", "master", "public"):
        (target / name).mkdir(exist_ok=True)
    for name, files in jars.items():
        replace_file(files[0], target / "jars" / f"{name}.jar")
    shutil.copytree(args.child_dist, target / "public/child", copy_function=replace_file, dirs_exist_ok=True)
    shutil.copytree(args.parent_dist, target / "public/parent", copy_function=replace_file, dirs_exist_ok=True)
    print(target)


if __name__ == "__main__":
    main()
