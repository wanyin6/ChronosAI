"""Build the portable ZIP from a PyInstaller output using the same Python environment."""
from hashlib import sha256
from importlib import metadata
from pathlib import Path
import sys
from zipfile import ZipFile, ZIP_DEFLATED


def package(executable: Path, target: Path):
    project = Path(__file__).resolve().parent
    runtime = Path(sys.base_prefix)
    if executable.name != "ChronosDesktop.exe" or not executable.is_file() or target.suffix.lower() != ".zip":
        raise ValueError("Expected ChronosDesktop.exe and an output .zip path")
    files = {
        "ChronosDesktop.exe": executable,
        "使用说明.txt": project / "README.md",
        "LICENSE.txt": project.parent / "LICENSE",
        "licenses/Python/LICENSE.txt": runtime / "LICENSE.txt",
        "licenses/Tcl-Tk/terms.txt": project / "third-party/Tcl-Tk.txt",
        "licenses/Tcl-Tk/tk-license.terms": runtime / "tcl/tk8.6/license.terms",
        "licenses/OpenSSL/Apache-2.0.txt": project.parent / "app/src/main/assets/licenses/Apache-2.0.txt",
    }
    components = ["Python " + sys.version.split()[0], "Tcl/Tk 8.6", "OpenSSL (Apache 2.0)"]
    for name in ("segno", "cryptography", "cffi", "pycparser", "pyinstaller", "packaging"):
        dist = metadata.distribution(name)
        components.append(dist.name + " " + dist.version)
        notices = [item for item in dist.files or [] if item.name.lower().startswith(("license", "notice", "copying"))
                   and any(part.endswith(".dist-info") for part in item.parts)]
        if not notices:
            raise RuntimeError(f"No license for {name}")
        for item in notices:
            files[f"licenses/{name}/{item.name}"] = item.locate()
    with ZipFile(target, "w", compression=ZIP_DEFLATED) as zip_out:
        for name, location in files.items():
            zip_out.write(location, name)
        zip_out.writestr("licenses/INDEX.txt", "Third-party notices (including build tools)\n" + "\n".join(components) +
                         "\nOpenSSL information: https://www.openssl.org/\n")
        zip_out.writestr("SHA256SUMS.txt", sha256(executable.read_bytes()).hexdigest() + "  ChronosDesktop.exe\n")
    with ZipFile(target) as check:
        if check.testzip() or check.read("ChronosDesktop.exe") != executable.read_bytes():
            raise RuntimeError("ZIP verification failed")
    print(f"Verified {target.name} ({target.stat().st_size} bytes) SHA-256 {sha256(target.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    package(Path(sys.argv[1]), Path(sys.argv[2]))
