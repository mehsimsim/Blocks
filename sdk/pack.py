#!/usr/bin/env python3
"""Build a signed Blocks v1 archive with Python 3 and OpenSSL 3."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile

MIB = 1024 * 1024
SEGMENT = re.compile(r"[a-z0-9_.-]{1,80}")
ED25519_SPKI = bytes.fromhex("302a300506032b6570032100")


def strict_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate key {key!r}")
        result[key] = value
    return result


def reject_constant(value):
    raise ValueError(f"Invalid JSON constant {value}")


def sign(root, key, destination):
    if destination.is_relative_to(root):
        raise ValueError("Write the package outside the source directory.")
    if key.is_relative_to(root):
        raise ValueError("Keep the signing key outside the source directory.")
    public_key = subprocess.check_output(
        ["openssl", "pkey", "-in", str(key), "-pubout", "-outform", "DER"]
    )
    if len(public_key) != len(ED25519_SPKI) + 32 or not public_key.startswith(ED25519_SPKI):
        raise ValueError("Expected an Ed25519 signing key.")

    files = {}
    for file in root.rglob("*"):
        if file.is_symlink():
            raise ValueError(f"Symlink in package {file}")
        if file.is_dir():
            continue
        if not file.is_file():
            raise ValueError(f"Expected a regular file {file}")
        path = file.relative_to(root).as_posix()
        if path == "signature" or len(path) > 240 or any(
            part in {".", ".."} or not SEGMENT.fullmatch(part) for part in path.split("/")
        ):
            raise ValueError(f"Invalid package path {path}")
        files[path] = file
    if "manifest.json" not in files or len(files) > 511:
        raise ValueError("Provide a manifest and at most 511 signed files.")
    manifest_file = files["manifest.json"]
    if manifest_file.stat().st_size > 256 * 1024:
        raise ValueError("Manifest exceeds 256 KiB.")
    manifest = json.loads(manifest_file.read_text(encoding="utf-8"), object_pairs_hook=strict_object,
                          parse_constant=reject_constant)
    if not isinstance(manifest, dict):
        raise ValueError("The manifest must be a JSON object.")
    manifest["signingKey"] = base64.b64encode(public_key[len(ED25519_SPKI):]).decode("ascii")
    manifest_bytes = json.dumps(manifest, ensure_ascii=False, allow_nan=False, separators=(",", ":")).encode("utf-8")
    if len(manifest_bytes) > 256 * 1024:
        raise ValueError("Manifest with signing key exceeds 256 KiB.")
    records = bytearray(b"blocks-package-v1\0" + struct.pack(">I", len(files)))
    expanded = 64

    with tempfile.TemporaryDirectory(dir=destination.parent) as temporary:
        temporary = Path(temporary)
        archive_path = temporary / "package.block"
        with ZipFile(archive_path, "w", ZIP_DEFLATED, allowZip64=False) as archive:
            for path, file in sorted(files.items()):
                digest = hashlib.sha256()
                size = 0
                limit = 256 * 1024 if path.endswith(".json") else 32 * MIB
                if path == "manifest.json":
                    archive.writestr(path, manifest_bytes)
                    size = len(manifest_bytes)
                    digest.update(manifest_bytes)
                else:
                    with file.open("rb") as source, archive.open(path, "w") as entry:
                        while chunk := source.read(64 * 1024):
                            size += len(chunk)
                            if size > limit or expanded + size > 128 * MIB:
                                raise ValueError(f"Expanded limit exceeded at {path}")
                            digest.update(chunk)
                            entry.write(chunk)
                expanded += size
                if expanded > 128 * MIB:
                    raise ValueError("Expanded package exceeds 128 MiB.")
                encoded = path.encode("ascii")
                records.extend(struct.pack(">H", len(encoded)) + encoded + struct.pack(">Q", size) + digest.digest())

            signing_input = temporary / "signing-input"
            signing_input.write_bytes(records)
            signature = subprocess.check_output(
                ["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", str(key), "-in", str(signing_input)]
            )
            if len(signature) != 64:
                raise ValueError("Expected a 64-byte signature.")
            archive.writestr("signature", signature)
        if archive_path.stat().st_size > 32 * MIB:
            raise ValueError("Package exceeds 32 MiB.")
        archive_path.replace(destination)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("--key", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    try:
        sign(args.source.resolve(strict=True), args.key.resolve(strict=True), args.output.resolve())
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
