"""Prepare pinned inference dependencies locally, without packaging personal files."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
import zipfile


ROOT = Path(__file__).resolve().parent
LOCAL = ROOT / "private"
PACK = LOCAL / "pack"
FILES = json.loads((ROOT / "offline.lock.json").read_text(encoding="utf8"))


def checksum(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def prepare(name, url, digest):
    if not re.fullmatch(r"(?:en/|ko/|moon/|zipformer/)?[A-Za-z0-9_.-]+", name) or ".." in name:
        raise ValueError(name)
    path = (LOCAL if name == "moon.aar" else PACK) / name
    path.parent.mkdir(exist_ok=True, parents=True)
    if path.exists() and checksum(path) == digest:
        return
    temp = path.with_suffix(path.suffix + ".part")
    subprocess.run(["curl", "-fLsS", "--retry", "3", "-o", str(temp), url], check=True)
    if checksum(temp) != digest:
        raise ValueError("Checksum mismatch for " + name)
    temp.replace(path)


def install_models(adb, serial, files=FILES, pack=PACK):
    """Debug build only. Limit all writes to this package's model directory."""
    target = [adb, "-s", serial]
    package = ["run-as", "app.fieldtranslate"]

    def command(*args):
        return subprocess.check_output(target + ["shell"] + package + list(args), text=True).strip()

    if not command("pwd").endswith("/app.fieldtranslate"):
        raise RuntimeError("Install the debug APK first")
    for name, _, digest in files:
        if name.endswith(".aar"):
            continue
        remote = "files/offline-v1/" + name
        part = remote + ".raw"
        source = pack / name
        if checksum(source) != digest:
            raise ValueError("Local checksum mismatch for " + name)
        size = source.stat().st_size
        command("mkdir", "-p", remote.rpartition("/")[0])
        if subprocess.run(target + ["shell"] + package + ["test", "-f", remote]).returncode == 0:
            if command("sha256sum", remote).split()[0] == digest:
                continue
        print("Copying", name, flush=True)
        # exec-in on Windows may omit the last incomplete block. Pad it, then
        # trim only our staging file. Promote after verifying the complete hash.
        args = target + ["exec-in"] + package + ["dd", "of=" + part, "bs=65536"]
        with subprocess.Popen(args, stdin=subprocess.PIPE) as p:
            with source.open("rb") as stream:
                while block := stream.read(1024 * 1024):
                    p.stdin.write(block)
            p.stdin.write(bytes(131072))
            p.stdin.flush()
            for _ in range(20):
                time.sleep(0.4)
                if int(command("stat", "-c", "%s", part)) >= size:
                    break
            p.stdin.close()
        if p.returncode or int(command("stat", "-c", "%s", part)) < size:
            raise RuntimeError("Transfer incomplete for " + name)
        command("truncate", "-s", str(size), part)
        if command("sha256sum", part).split()[0] != digest:
            raise ValueError("Device checksum mismatch for " + name)
        command("mv", part, remote)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--device", help="Explicit adb serial. Omit for PC-only preparation.")
    parser.add_argument("--adb", default="adb")
    args = parser.parse_args()
    for item in FILES:
        prepare(*item)
    # Use the full ONNX Runtime for OPUS and Moonshine, avoiding duplicate JNI libraries.
    with zipfile.ZipFile(LOCAL / "moon.aar") as src, zipfile.ZipFile(LOCAL / "moon-runtime.aar", "w") as dst:
        for k in src.namelist():
            if not k.endswith("libonnxruntime.so"):
                dst.writestr(k, src.read(k))
    if args.device:
        install_models(args.adb, args.device)


if __name__ == "__main__":
    main()
