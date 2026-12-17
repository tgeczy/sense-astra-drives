#!/usr/bin/env python3
"""Build Astra Drives on Windows, Linux or macOS. No device access."""
from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent
SDK = ROOT / "braillesense-sdk"
OUT = ROOT / "out"
REVISION = "6b4b028bbd494919d5f20e2f4243017de4ffc6cc"
NDK_VERSION = "27.3.13750724"
LOUIS = "3.40.0"
LOUIS_SHA = "0527738de38be935dca6e9e0031d4700a07cb4ccf6e078939f330268bd482231"
JARS = {
    "org/codelibs/jcifs/3.0.6/jcifs-3.0.6.jar":
        "498f93fb054fa9f3b4e9ffb785b61ab278e3ebd4f293c724cc4392eecb53cc50",
    "org/slf4j/slf4j-api/1.7.36/slf4j-api-1.7.36.jar":
        "d3ef575e3e4979678dc01bf1dcce51021493b4d11fb7f1be8ad982877c16a1c0",
    "org/slf4j/slf4j-nop/1.7.36/slf4j-nop-1.7.36.jar":
        "c214958b07816cb4412b30c7bdbd4308ffdc6ba2a83767b8f3a9229cbd9274d6",
    "org/bouncycastle/bcprov-jdk18on/1.85/bcprov-jdk18on-1.85.jar":
        "20af26bf6060bb8005cc2389916812c1e0e998dc48d2ced7131b89461b54cff7",
}
LIB = "arm64-v8a/libbraillesense-louis.so"
PAYLOAD = ("out/AstraDrives.apk", "out/netmount", "out/mount", "helper/common.sh",
           "helper/drives.sh", "helper/92-astradrives.sh", "helper/control.sh")
TABLES = "assets/louis/liblouis/tables/"
SUFFIXES = {".ctb", ".utb", ".cti", ".uti", ".tbl", ".dis", ".dic"}
SOURCES = ("commonTranslationFunctions compileTranslationTable logging lou_backTranslateString "
           "lou_translateString maketable metadata pattern utils").split()


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fetch(url, expected, offline):
    cache = OUT / "deps"
    cache.mkdir(exist_ok=True, parents=True)
    path = cache / url.rsplit("/", 1)[1]
    if not path.exists():
        require(not offline, f"Missing {path.name} in out/deps. Run once without --offline.")
        print("Fetching", path.name, flush=True)
        with tempfile.TemporaryDirectory(dir=cache) as tmp:
            partial = Path(tmp) / "download"
            req = urllib.request.Request(url, headers={"User-Agent": "AstraDrives-build"})
            with urllib.request.urlopen(req, timeout=60) as response, partial.open("wb") as output:
                require(response.geturl().startswith("https://"), "Refused a non-HTTPS redirect.")
                shutil.copyfileobj(response, output)
            require(sha(partial) == expected, f"Checksum mismatch for {path.name}")
            partial.replace(path)
    require(sha(path) == expected, f"Wrong checksum for {path}. Remove this file, then retry.")
    return path


def tools():
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    require(home, "Set ANDROID_HOME to the Android SDK directory.")
    os.environ["ANDROID_HOME"] = home
    ndk = Path(os.environ.get("ANDROID_NDK_HOME") or Path(home) / "ndk" / NDK_VERSION)
    bins = list((ndk / "toolchains/llvm/prebuilt").glob("*/bin"))
    require(len(bins) == 1, f"Install Android NDK {NDK_VERSION} or set ANDROID_NDK_HOME.")
    suffix = ".exe" if os.name == "nt" else ""
    return [bins[0] / (tool + suffix) for tool in ("clang", "llvm-strip", "llvm-readelf")]


def write(path, data):
    path.parent.mkdir(exist_ok=True, parents=True)
    if not path.exists() or path.read_bytes() != data:
        path.write_bytes(data)


def prepare_sdk():
    require((SDK / ".git").exists(), "Run git submodule update --init --recursive first.")
    rev = subprocess.check_output(["git", "-C", SDK, "rev-parse", "HEAD"], text=True).strip()
    require(rev == REVISION, "SDK revision mismatch. Run git submodule update --init --recursive.")
    # Work from the pinned Git objects, independent of autocrlf and local edits.
    data = subprocess.check_output(["git", "-c", "core.autocrlf=false", "-C", SDK,
                                    "archive", REVISION, "src/main", "native/louis.c"])
    with tempfile.TemporaryDirectory(dir=OUT) as work:
        tmp = Path(work)
        with tarfile.open(fileobj=io.BytesIO(data)) as archive:
            for entry in archive:
                if not entry.isfile():
                    continue
                require(".." not in entry.name and not entry.name.startswith("/"), "Bad SDK path")
                write(tmp / entry.name, archive.extractfile(entry).read())
        # Apply in the generated folder, without altering the submodule or its index.
        subprocess.run(["git", "-c", "core.autocrlf=false", "apply", "--whitespace=nowarn", "--directory=" +
                        (tmp / "src/main").relative_to(ROOT).as_posix(), "sdk/bs6.patch"],
                       cwd=ROOT, check=True)
        main = tmp / "src/main"
        for src in main.rglob("*"):
            if src.is_file():
                write(OUT / "sdk" / src.relative_to(main), src.read_bytes())
        write(OUT / "native/louis.c", (tmp / "native/louis.c").read_bytes())


def release_source(offline):
    name = f"liblouis-{LOUIS}"
    path = fetch(f"https://github.com/liblouis/liblouis/releases/download/v{LOUIS}/{name}.tar.gz",
                 LOUIS_SHA, offline)
    root = OUT / "deps" / name
    # Only regular, named build inputs. No archive links, ownership or modes.
    with tarfile.open(path) as archive:
        for entry in archive:
            if not entry.isfile() or not entry.name.startswith(name + "/"):
                continue
            rel = entry.name[len(name)+1:]
            if re.fullmatch(r"configure\.ac|liblouis/[\w.+-]+\.(?:c|h|h\.in)|tables/[\w.+-]+", rel):
                write(root / rel, archive.extractfile(entry).read())
    return root


def source_tables(directory, offline):
    tables = {p.name: p.read_bytes() for p in directory.iterdir()
              if p.is_file() and p.suffix in SUFFIXES}
    # Raw Git checkouts don't have the generated Dutch tables. Prefer m4.
    # Windows users can reuse matching generated files from the verified release.
    for name in ("nl-chardefs.uti", "nl-NL-g0.utb"):
        template = directory / (name + ".in")
        if name in tables or not template.is_file():
            continue
        if shutil.which("m4"):
            tables[name] = subprocess.check_output(["m4", "-G", template], cwd=directory)
        else:
            release = release_source(offline) / "tables"
            require(template.read_bytes().replace(b"\r\n", b"\n") == (release / template.name).read_bytes(),
                    f"Install GNU m4 to generate {name} for this revision of liblouis.")
            tables[name] = (release / name).read_bytes()
    return tables


def build_louis(source, lib, clang, strip, offline):
    directory = source / "liblouis"
    require((directory / "liblouis.h.in").is_file() and (source / "tables").is_dir(),
            "--liblouis needs the source root containing liblouis/ and tables/.")
    version = re.search(r"AC_INIT\(\[Liblouis\],\s*\[([0-9.]+)\]", (source / "configure.ac").read_text())
    require(version, "Cannot determine liblouis version from configure.ac.")
    generated = OUT / "native"
    header = (directory / "liblouis.h.in").read_bytes().replace(b"@WIDECHAR_TYPE@", b"unsigned short int")
    write(generated / "liblouis.h", header)
    write(generated / "config.h", f'#define PACKAGE_VERSION "{version[1]}"\n#define TABLESDIR ""\n'.encode())
    # Same UTF-16 ABI and JNI bridge as the SDK. Use clang directly on all hosts.
    subprocess.run([clang, "--target=aarch64-linux-android28", "-shared", "-fPIC", "-O2", "-DNDEBUG",
                    "-w", "-I", generated, "-I", directory, "-Wl,-z,max-page-size=16384",
                    "-Wl,--gc-sections", "-ffunction-sections", "-fdata-sections",
                    *[directory / (unit + ".c") for unit in SOURCES], generated / "louis.c",
                    "-o", lib], check=True)
    subprocess.run([strip, "--strip-unneeded", lib], check=True)
    print("Built the SDK's JNI bridge against liblouis", version[1])
    return source_tables(source / "tables", offline)


def switchboard(apk, lib):
    require(apk.is_file(), "--switchboard needs a trusted, complete Switchboard APK.")
    with zipfile.ZipFile(apk) as z:
        require("lib/" + LIB in z.namelist(), "This APK has no arm64 BrailleSense liblouis bridge.")
        write(lib, z.read("lib/" + LIB))
        return {entry.filename[len(TABLES):]: z.read(entry) for entry in z.infolist()
                if entry.filename.startswith(TABLES) and Path(entry.filename).suffix in SUFFIXES}


def build_tables(tables, compact):
    # The SDK uses the former Spanish uncontracted table name. Since 3.40
    # its contents are in es-g1.ctb. Keep the original SDK lookup working.
    if "es.tbl" not in tables and "es-g1.ctb" in tables:
        tables["es.tbl"] = b"include es-g1.ctb\n"
    settings = (OUT / "sdk/kotlin/dev/emassey0135/braillesense/braille/BrailleSettings.kt").read_text(encoding="utf-8")
    roots = sorted(set(re.findall(r'"([^"]+\.(?:ctb|utb|tbl))"', settings)))
    require("en-us-comp8.ctb" in roots and "en-us-g2.ctb" in roots, "Missing SDK table names")

    def closure(root):
        seen = set()

        def visit(name):
            if name in seen:
                return
            require(re.fullmatch(r"[\w.+-]+", name) and name in tables,
                    f"Missing or invalid table {name!r} required by {root}. Use the pinned liblouis release.")
            seen.add(name)
            for dep in re.findall(rb"(?m)^[ \t]*include[ \t]+(\S+)", tables[name]):
                visit(dep.decode("utf-8"))

        visit(root)
        return sorted(seen)

    index = {name: closure(name) for name in roots}
    all_files = set().union(*index.values())
    bundled = set().union(*(deps for name, deps in index.items()
                          if not compact or name.startswith(("en-us-", "en-ueb-"))))
    if compact and tables.get("es.tbl") == b"include es-g1.ctb\n":
        bundled.add("es.tbl")
    assets = OUT / "tables"
    write(assets / "table-index.txt", "".join(f"{n} {' '.join(v)}\n" for n,v in index.items()).encode())
    write(assets / "table-hashes.txt", "".join(
        n+" "+base64.b64encode(hashlib.sha256(tables[n]).digest()).decode()+"\n"
        for n in sorted(all_files)).encode())
    for file in bundled:
        write(assets / "bundled" / file, tables[file])
    # A previous standalone build may contain more languages.
    for file in (assets / "bundled").iterdir():
        if file.is_file() and file.name not in bundled and file.suffix in SUFFIXES:
            file.unlink()
    print(f"Bundled {len(bundled)} of {len(all_files)} files for {len(index)} SDK tables.")


def build_helpers(clang):
    for name in ("mount", "netmount"):
        subprocess.run([clang, "--target=aarch64-linux-android31", "-Wall", "-Wextra", "-Werror",
                        "-O2", "-fstack-protector-strong", "-D_FORTIFY_SOURCE=2", "-fPIE", "-pie",
                        "-Wl,-z,relro,-z,now,-z,noexecstack,-z,max-page-size=16384",
                        "-o", OUT / name, ROOT / "native" / (name+".c")], check=True)


def check_disk():
    src = ROOT / "app/src/main/java"
    java = Path(os.environ["JAVA_HOME"]) / "bin" if os.environ.get("JAVA_HOME") else Path()
    cp = os.pathsep.join(str(OUT / "deps" / jar.split("/")[-1]) for jar in JARS)
    classes = OUT / "tests"
    classes.mkdir(exist_ok=True)
    subprocess.run([java / "javac", "-encoding", "UTF-8", "-d", classes, "-cp", cp,
                    *sorted(src.rglob("*.java")), ROOT / "tests/DiskCheck.java"], check=True)
    subprocess.run([java / "java", "-cp", str(classes)+os.pathsep+cp,
                    "com.extra.han.astradrives.DiskCheck"], check=True)


def verify_apk(apk, compact):
    with zipfile.ZipFile(apk) as z:
        require(z.testzip() is None, "APK failed its CRC check.")
        require(z.read("lib/" + LIB) == (OUT / "jniLibs" / LIB).read_bytes(),
                "Unexpected liblouis bridge in APK.")
        index = {}
        for line in z.read("assets/table-index.txt").decode().splitlines():
            name, *deps = line.split()
            index[name] = deps
        hashes = dict(line.split() for line in z.read("assets/table-hashes.txt").decode().splitlines())
        require(len(index) == 61 and set().union(*index.values()) == set(hashes), "Incomplete table index.")
        bundled = {n[len("assets/bundled/"):] for n in z.namelist() if n.startswith("assets/bundled/")}
        for name, deps in index.items():
            if not compact or name.startswith(("en-us-", "en-ueb-")):
                require(bundled.issuperset(deps), f"Missing bundled table dependencies for {name}.")
        for name in bundled:
            value = hashlib.sha256(z.read("assets/bundled/" + name)).digest()
            require(base64.b64encode(value).decode() == hashes.get(name), f"Wrong table {name}.")
        print(f"Verified {len(bundled)} bundled files and the arm64 JNI library.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--liblouis", type=Path, help="Build with a local liblouis source tree")
    source.add_argument("--switchboard", type=Path, help="Use the JNI bridge and tables from a trusted Switchboard APK")
    parser.add_argument("--scratch", action="store_true", help="Include the optional Selvas scratch drive in the menu")
    parser.add_argument("--offline", action="store_true", help="Use already downloaded dependencies")
    parser.add_argument("--test-only", action="store_true", help="Only run the JVM path and FUSE checks")
    args = parser.parse_args()
    OUT.mkdir(exist_ok=True)
    require(not OUT.is_symlink() and OUT.resolve().parent == ROOT, "Unexpected output directory")
    if not args.test_only:
        (OUT / "install.json").unlink(missing_ok=True)
    for jar, expected in JARS.items():
        fetch("https://repo.maven.apache.org/maven2/" + jar, expected, args.offline)
    check_disk()
    if args.test_only:
        return
    prepare_sdk()
    clang, strip, readelf = tools()
    lib = OUT / "jniLibs" / LIB
    lib.parent.mkdir(exist_ok=True, parents=True)
    if args.switchboard:
        tables = switchboard(args.switchboard.resolve(), lib)
    else:
        source = args.liblouis.resolve() if args.liblouis else release_source(args.offline)
        tables = build_louis(source, lib, clang, strip, args.offline)
    syms = subprocess.check_output([readelf, "--dyn-syms", "--wide", lib], text=True)
    require(lib.read_bytes()[:6] == b"\x7fELF\x02\x01" and lib.read_bytes()[18:20] == b"\xb7\x00"
            and all("Java_dev_emassey0135_braillesense_braille_Louis_"+name in syms
                    for name in ("setDataPath", "translate", "backTranslate")),
            "Incompatible arm64 SDK library. Try the default source build.")
    build_tables(tables, args.switchboard is not None)
    build_helpers(clang)
    wrapper = SDK / ("gradlew.bat" if os.name == "nt" else "gradlew")
    cmd = [wrapper] if os.name == "nt" else ["sh", wrapper]
    cmd += ["--no-daemon", "--no-configuration-cache", "-Pkotlin.compiler.execution.strategy=in-process",
            "-PastraScratch=" + str(args.scratch).lower(), ":app:assembleRelease"]
    if args.offline:
        cmd.append("--offline")
    subprocess.run(cmd, cwd=ROOT, check=True)
    result = ROOT / "app/build/outputs/apk/release/app-release.apk"
    verify_apk(result, args.switchboard is not None)
    shutil.copyfile(result, OUT / "AstraDrives.apk")
    meta = {"scratch": args.scratch, "sha256": {p: sha(ROOT / p) for p in PAYLOAD}}
    write(OUT / "install.json", json.dumps(meta, indent=2).encode())
    print("Built out/AstraDrives.apk and both arm64 helpers. No device changes.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        sys.exit(f"Build failed. {error}")
