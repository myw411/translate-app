"""Optional private INT4 trial. Never install the upstream sample application."""
import argparse
import importlib.util
import shutil
import tarfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("offline", ROOT / "prepare-offline.py")
offline = importlib.util.module_from_spec(spec)
spec.loader.exec_module(offline)
work = offline.LOCAL / "vox"
name = "sherpa-onnx-voxnexus-mt-0.6b-int4"
base = "https://github.com/k2-fsa/sherpa-onnx/releases/download/mt-models/" + name
api = "https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/ad851e937bf70b2f8fa6eb6d94aa52c1989d86e4/"
files = ("LICENSE", "GEMMA_TERMS", "NOTICE", "README.md", "encoder.onnx",
         "decoder.onnx", "tokenizer.json", "shared_weights.data")


def fetch(file, url, digest):
    path = work / file
    if not path.exists() or offline.checksum(path) != digest:
        part = path.with_suffix(".part")
        offline.subprocess.run(["curl", "-fLsS", "--retry", "3", "-o", str(part), url], check=True)
        if offline.checksum(part) != digest:
            raise ValueError(file)
        part.replace(path)
    return path


def runtime():
    # Use only two native libraries. Preserve their SONAMEs in a separate Android process.
    apk = fetch("runtime.apk", base + "-arm64-v8a.apk",
                "33542d9c7890dad0003e3bb54a55740f13fbef9c0f11b10540e3eea21591a246")
    binding = fetch("mt24.kt", api + "sherpa-onnx/kotlin-api/MachineTranslation.kt",
                    "24bc337064fb18bc1b2df0c97845355dfea65de386a906dfd5789aa4e91fd466")
    lib = work / "jni/arm64-v8a"
    lib.mkdir(exist_ok=True, parents=True)
    with zipfile.ZipFile(apk) as z:
        for src, dest in (("onnxruntime", "vox-ort"), ("sherpa-onnx-jni", "vox-mt")):
            (lib / f"lib{dest}.so").write_bytes(z.read(f"lib/arm64-v8a/lib{src}.so"))
    src = work / "src"
    src.mkdir(exist_ok=True)
    kotlin = binding.read_text(encoding="utf8").replace('System.loadLibrary("sherpa-onnx-jni")',
        'System.loadLibrary("vox-ort")\n            System.loadLibrary("vox-mt")')
    (src / "MachineTranslation.kt").write_text(
        "// Modified for isolated runtime loading in the field translator.\n" + kotlin, encoding="utf8")


def models(adb, device):
    archive = fetch("int4.tar.bz2", base + ".tar.bz2",
                    "61e4beb2d6ab530a2eccbf47c247e3a1f8a199c58eaf7e9b8367cf6ffbec513c")
    folder = work / "models/vox"
    folder.mkdir(exist_ok=True, parents=True)
    with tarfile.open(archive, "r|bz2") as tar:
        for entry in tar:
            short = entry.name.removeprefix(name + "/")
            if entry.isfile() and short in files and entry.name == name + "/" + short:
                with tar.extractfile(entry) as stream, (folder / short).open("wb") as out:
                    shutil.copyfileobj(stream, out)
    manifest = [("vox/" + f, "", offline.checksum(folder / f)) for f in files]
    if device:
        offline.install_models(adb, device, manifest, folder.parent)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--int4", action="store_true", help="Also prepare weights subject to VoxNexus and Gemma terms")
    cli.add_argument("--device", help="Explicit adb serial. Only transfer the INT4 model with --int4.")
    cli.add_argument("--adb", default="adb")
    args = cli.parse_args()
    work.mkdir(exist_ok=True, parents=True)
    runtime()
    if args.int4:
        models(args.adb, args.device)
