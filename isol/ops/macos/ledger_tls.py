import argparse
import os
from pathlib import Path
import secrets
import subprocess
import tempfile


CA_CONFIG = """\
[req]
distinguished_name = issuer
x509_extensions = ca
prompt = no
[issuer]
CN = iSOL {service_name} CA
[ca]
basicConstraints = critical,CA:TRUE,pathlen:0
keyUsage = critical,keyCertSign,cRLSign
subjectKeyIdentifier = hash
"""

SERVER_EXTENSIONS = """\
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature,keyEncipherment
extendedKeyUsage = serverAuth
subjectAltName = DNS:{hostname}
"""


def openssl(*args):
    return subprocess.run(["openssl", *args], stdout=subprocess.PIPE, check=True).stdout


def valid_for(certificate, days):
    return subprocess.run(["openssl", "x509", "-in", certificate, "-checkend", str(days * 86400), "-noout"],
                          stdout=subprocess.DEVNULL, check=False).returncode == 0


def matching_key(certificate, key):
    return openssl("x509", "-in", certificate, "-pubkey", "-noout") == openssl("pkey", "-in", key, "-pubout")


def new_service_certificate(work, ca, ca_key, server_key, hostname):
    csr = work / "server.csr"
    extensions = work / "server.ext"
    certificate = work / f"{hostname}.crt"
    extensions.write_text(SERVER_EXTENSIONS.format(hostname=hostname))
    openssl("req", "-new", "-key", server_key, "-subj", f"/CN={hostname}", "-out", csr)
    openssl("x509", "-req", "-in", csr, "-CA", ca, "-CAkey", ca_key, "-set_serial",
            "0x" + secrets.token_hex(16), "-sha256", "-days", "365", "-extfile", extensions, "-out", certificate)
    openssl("verify", "-purpose", "sslserver", "-CAfile", ca, certificate)
    return certificate


def prepare_ledger_tls(deployment):
    prepare_service_tls(deployment, "ledger")


def prepare_mission_tls(deployment):
    prepare_service_tls(deployment, "mission")


def prepare_service_tls(deployment, service):
    target = Path(deployment) / f"{service}-tls"
    if not target.exists():
        with tempfile.TemporaryDirectory(dir=target.parent, prefix=f"{service}-tls-") as staging:
            work = Path(staging)
            generated = work / "issued"
            generated.mkdir(mode=0o700)
            ca = generated / "ca.crt"
            ca_key = generated / "ca.key"
            server_key = generated / f"{service}.key"
            ca_config = work / "ca.cnf"
            ca_config.write_text(CA_CONFIG.format(service_name=service.capitalize()))
            openssl("genrsa", "-out", ca_key, "3072")
            openssl("genrsa", "-out", server_key, "2048")
            ca_key.chmod(0o600)
            server_key.chmod(0o600)
            openssl("req", "-new", "-x509", "-config", ca_config, "-key", ca_key,
                    "-days", "1825", "-sha256", "-out", ca)
            certificate = new_service_certificate(work, ca, ca_key, server_key, service)
            os.replace(certificate, generated / f"{service}.crt")
            generated.rename(target)
        return

    ca = target / "ca.crt"
    ca_key = target / "ca.key"
    certificate = target / f"{service}.crt"
    server_key = target / f"{service}.key"
    if not all(path.is_file() for path in (ca, ca_key, certificate, server_key)):
        raise ValueError(f"Incomplete TLS files in {target}. Restore the existing CA and certificate.")
    if not valid_for(ca, 365) or not matching_key(ca, ca_key):
        raise ValueError(f"The CA in {target} needs coordinated replacement before another certificate can be issued.")
    if not matching_key(certificate, server_key):
        raise ValueError(f"The certificate and private key in {target} do not match.")
    if valid_for(certificate, 30):
        openssl("verify", "-purpose", "sslserver", "-CAfile", ca, certificate)
        return
    with tempfile.TemporaryDirectory(dir=target, prefix="renew-") as staging:
        renewed = new_service_certificate(Path(staging), ca, ca_key, server_key, service)
        os.replace(renewed, certificate)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Prepare an internal iSOL service certificate.")
    parser.add_argument("deployment", type=Path)
    parser.add_argument("--service", choices=("ledger", "mission"), default="ledger")
    args = parser.parse_args()
    args.deployment.mkdir(parents=True, exist_ok=True)
    prepare_service_tls(args.deployment, args.service)
