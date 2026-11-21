# SPDX-License-Identifier: Apache-2.0
"""Throwaway device and edge material for the lab clean install (tools/lab/clean-install.sh).

Stands in for the device-CA signer, which is a separate service built outside this repository: it makes a device CA
and one device certificate in the signer's profile (CA: ``CA:true pathlen=0``, keyCertSign + cRLSign; device:
``CA:false``, digitalSignature, EKU clientAuth, 90 days), registers that device with the plugin's own registry writer
(``glasses.registry.Registry``) and leaves ``devices.json`` + ``device-ca.pem`` for the script to publish. It also makes
a lab edge CA and a loopback server certificate for the TLS edge stand-in. Every key is new on every run and lives
only in the run directory. Run with the pinned Hermes venv and ``PYTHONPATH`` = the plugin directory.

Usage: ``lab_material.py OUT_DIR LANE``. Prints one line ``device_id=<id>``; the token goes to ``OUT_DIR/phone/token``
(mode 0600), never to stdout or argv.
"""

from __future__ import annotations

import ipaddress
import os
import sys
from datetime import UTC, datetime, timedelta
from hashlib import sha256
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID

from glasses.registry import Registry

NOW = datetime.now(UTC).replace(microsecond=0)
Key = ec.EllipticCurvePrivateKey


USAGE_BITS = (
    "digital_signature",
    "content_commitment",
    "key_encipherment",
    "data_encipherment",
    "key_agreement",
    "key_cert_sign",
    "crl_sign",
    "encipher_only",
    "decipher_only",
)


def _usage(*bits: str) -> x509.KeyUsage:
    return x509.KeyUsage(**{name: name in bits for name in USAGE_BITS})


def _builder(subject: str, issuer: str, key: Key, days: int) -> x509.CertificateBuilder:
    return (
        x509
        .CertificateBuilder()
        .subject_name(x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, subject)]))
        .issuer_name(x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, issuer)]))
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(NOW - timedelta(days=1))
        .not_valid_after(NOW + timedelta(days=days))
        .add_extension(x509.SubjectKeyIdentifier.from_public_key(key.public_key()), critical=False)
    )


def make_ca(cn: str) -> tuple[Key, x509.Certificate]:
    key = ec.generate_private_key(ec.SECP256R1())
    builder = _builder(cn, cn, key, 30).add_extension(x509.BasicConstraints(ca=True, path_length=0), critical=True)
    builder = builder.add_extension(_usage("key_cert_sign", "crl_sign"), critical=True)
    return key, builder.sign(key, hashes.SHA256())


def make_leaf(ca: tuple[Key, x509.Certificate], cn: str, eku: x509.ObjectIdentifier) -> tuple[Key, x509.Certificate]:
    ca_key, ca_cert = ca
    key = ec.generate_private_key(ec.SECP256R1())
    ca_cn = ca_cert.subject.get_attributes_for_oid(NameOID.COMMON_NAME)[0].value
    builder = _builder(cn, str(ca_cn), key, 30)
    builder = builder.add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
    builder = builder.add_extension(_usage("digital_signature"), critical=True)
    builder = builder.add_extension(x509.ExtendedKeyUsage([eku]), critical=False)
    aki = x509.SubjectKeyIdentifier.from_public_key(ca_key.public_key()).digest
    builder = builder.add_extension(x509.AuthorityKeyIdentifier(aki, None, None), critical=False)
    if eku == ExtendedKeyUsageOID.SERVER_AUTH:
        san = x509.SubjectAlternativeName([x509.IPAddress(ipaddress.ip_address("127.0.0.1"))])
        builder = builder.add_extension(san, critical=False)
    return key, builder.sign(ca_key, hashes.SHA256())


def _write(path: Path, data: bytes, mode: int) -> None:
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, mode)
    with os.fdopen(fd, "wb") as out:
        out.write(data)


def _pem(cert: x509.Certificate) -> bytes:
    return cert.public_bytes(serialization.Encoding.PEM)


def _key_pem(key: Key) -> bytes:
    fmt = serialization.PrivateFormat.PKCS8
    return key.private_bytes(serialization.Encoding.PEM, fmt, serialization.NoEncryption())


def main(out: Path, lane: str) -> int:
    for name in ("phone", "edge", "signer"):
        (out / name).mkdir(mode=0o750)
    device_ca = make_ca("lab device CA")
    dev_key, dev_cert = make_leaf(device_ca, "lab glasses device", ExtendedKeyUsageOID.CLIENT_AUTH)
    edge_ca = make_ca("lab edge CA")
    srv_key, srv_cert = make_leaf(edge_ca, "127.0.0.1", ExtendedKeyUsageOID.SERVER_AUTH)
    fingerprint = sha256(dev_cert.public_bytes(serialization.Encoding.DER)).hexdigest()
    device, token = Registry(out / "signer" / "state").add("lab-device", fingerprint, [lane])
    _write(out / "signer" / "device-ca.pem", _pem(device_ca[1]), 0o640)
    _write(out / "phone" / "device.pem", _pem(dev_cert), 0o600)
    _write(out / "phone" / "device.key", _key_pem(dev_key), 0o600)
    _write(out / "phone" / "edge-ca.pem", _pem(edge_ca[1]), 0o600)
    _write(out / "phone" / "token", token.encode("ascii"), 0o600)
    _write(out / "edge" / "server.pem", _pem(srv_cert), 0o640)
    _write(out / "edge" / "server.key", _key_pem(srv_key), 0o640)
    _write(out / "edge" / "device-ca.pem", _pem(device_ca[1]), 0o640)
    sys.stdout.write(f"device_id={device.device_id}\n")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("usage: lab_material.py OUT_DIR LANE")
    sys.exit(main(Path(sys.argv[1]), sys.argv[2]))
