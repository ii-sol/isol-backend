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
CN = iSOL Ledger CA
[ca]
basicConstraints = critical,CA:TRUE,pathlen:0
keyUsage = critical,keyCertSign,cRLSign
subjectKeyIdentifier = hash
"""

LEDGER_EXTENSIONS = """\
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature,keyEncipherment
extendedKeyUsage = serverAuth
subjectAltName = DNS:ledger
"""


def openssl(*args):
    return subprocess.run(["openssl", *args], stdout=subprocess.PIPE, check=True).stdout


def valid_for(certificate, days):
    return subprocess.run(["openssl", "x509", "-in", certificate, "-checkend", str(days * 86400), "-noout"],
                          stdout=subprocess.DEVNULL, check=False).returncode == 0


def matching_key(certificate, key):
    return openssl("x509", "-in", certificate, "-pubkey", "-noout") == openssl("pkey", "-in", key, "-pubout")


def new_ledger_certificate(work, ca, ca_key, ledger_key):
    csr = work / "ledger.csr"
    extensions = work / "ledger.ext"
    certificate = work / "ledger.crt"
    extensions.write_text(LEDGER_EXTENSIONS)
    openssl("req", "-new", "-key", ledger_key, "-subj", "/CN=ledger", "-out", csr)
    openssl("x509", "-req", "-in", csr, "-CA", ca, "-CAkey", ca_key, "-set_serial",
            "0x" + secrets.token_hex(16), "-sha256", "-days", "365", "-extfile", extensions, "-out", certificate)
    openssl("verify", "-purpose", "sslserver", "-CAfile", ca, certificate)
    return certificate


def prepare_ledger_tls(deployment):
    target = Path(deployment) / "ledger-tls"
    if not target.exists():
        with tempfile.TemporaryDirectory(dir=target.parent, prefix="ledger-tls-") as staging:
            work = Path(staging)
            generated = work / "issued"
            generated.mkdir(mode=0o700)
            ca = generated / "ca.crt"
            ca_key = generated / "ca.key"
            ledger_key = generated / "ledger.key"
            ca_config = work / "ca.cnf"
            ca_config.write_text(CA_CONFIG)
            openssl("genrsa", "-out", ca_key, "3072")
            openssl("genrsa", "-out", ledger_key, "2048")
            ca_key.chmod(0o600)
            ledger_key.chmod(0o600)
            openssl("req", "-new", "-x509", "-config", ca_config, "-key", ca_key,
                    "-days", "1825", "-sha256", "-out", ca)
            certificate = new_ledger_certificate(work, ca, ca_key, ledger_key)
            os.replace(certificate, generated / "ledger.crt")
            generated.rename(target)
        return

    ca = target / "ca.crt"
    ca_key = target / "ca.key"
    ledger = target / "ledger.crt"
    ledger_key = target / "ledger.key"
    if not all(path.is_file() for path in (ca, ca_key, ledger, ledger_key)):
        raise ValueError(f"Incomplete TLS files in {target}. Restore the existing ledger CA and certificate.")
    if not valid_for(ca, 365) or not matching_key(ca, ca_key):
        raise ValueError(f"The ledger CA in {target} needs coordinated replacement before another certificate can be issued.")
    if not matching_key(ledger, ledger_key):
        raise ValueError(f"The ledger certificate and private key in {target} do not match.")
    if valid_for(ledger, 30):
        openssl("verify", "-purpose", "sslserver", "-CAfile", ca, ledger)
        return
    with tempfile.TemporaryDirectory(dir=target, prefix="renew-") as staging:
        certificate = new_ledger_certificate(Path(staging), ca, ca_key, ledger_key)
        os.replace(certificate, ledger)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Prepare the deployment's private ledger TLS certificates.")
    parser.add_argument("deployment", type=Path)
    args = parser.parse_args()
    args.deployment.mkdir(parents=True, exist_ok=True)
    prepare_ledger_tls(args.deployment)
