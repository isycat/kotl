"""The page at https://dittocode.isy.cat: the playground, with the K2 compiler that checks its Kotlin beside it.

    ../gradlew -p . wasmJsBrowserDistribution k2Libraries
    python site.py build              gathers it in build/site
    python site.py deploy <directory> <Google Cloud project> <Hosting site>

The compiler's runtime is staged by dittoCODE's own script, at the commit named here. A deploy goes through Firebase
Hosting's API as the account signed in to gcloud, which only hands over an access token: no token is written anywhere.
"""
from concurrent.futures import ThreadPoolExecutor
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import urllib.request

root = Path(__file__).resolve().parent
DITTOCODE = "https://raw.githubusercontent.com/isycat/dittoCODE/ffcb1166295c3b77f74e86e5722a114c97cf66eb/"
API = "https://firebasehosting.googleapis.com/v1beta1"

# Cross-origin isolated, which the compiler's shared memory needs. Asked about on every load, so a deploy shows at once
# and what is unchanged is not fetched again. Unlisted, like the sibling pages.
SERVED_AS = {"headers": [
    {"glob": "**", "headers": {
        "Cache-Control": "no-cache",
        "X-Robots-Tag": "noindex, nofollow",
        "Cross-Origin-Opener-Policy": "same-origin",
        "Cross-Origin-Embedder-Policy": "require-corp",
    }},
    {"glob": "**/*.wasm", "headers": {"Content-Type": "application/wasm"}},
    {"glob": "licences/**", "headers": {"Content-Type": "text/plain; charset=utf-8"}},
]}

SCRIPT = '<script type="application/javascript" src="playground.js"></script>'
K2_SCRIPTS = '''<meta name="robots" content="noindex, nofollow">
    <link rel="license" href="licences/README.txt">
    <script src="k2/openjdk21-web.js" data-coi="off"></script>
    <script src="k2/browser.js"></script>
    '''
LICENCES = """What this page is made of
kotl: licences/kotl.txt
dittoCODE: licences/dittocode.txt
OpenJDK 21 for WebAssembly, GPL 2 with the Classpath Exception: licences/openjdk/
  source: https://github.com/openjdk/jdk21u (tag jdk-21.0.10-ga), with the recipe and patches in licences/openjdk/source/
Kotlin compiler, standard library, kotlinx.coroutines and kotlinx.serialization, Apache 2.0: licences/apache-2.0.txt
  source: https://github.com/JetBrains/kotlin, https://github.com/Kotlin
Compose Multiplatform, Apache 2.0, and Skiko: https://github.com/JetBrains/compose-multiplatform, https://github.com/JetBrains/skiko
Source Code Pro, SIL Open Font Licence 1.1: https://github.com/adobe-fonts/source-code-pro
"""


def stage_k2():
    """dittoCODE's browser compiler (docs/k2-standalone.md) in build/k2, from the jars the build gathered."""
    scripts = root / "build/dittocode"
    scripts.mkdir(parents=True, exist_ok=True)
    for name in ("scripts/k2/browser.py", "scripts/k2/browser.js", "LICENSE"):
        with urllib.request.urlopen(DITTOCODE + name, timeout=60) as response:
            (scripts / Path(name).name).write_bytes(response.read())
    subprocess.run([sys.executable, str(scripts / "browser.py"), str(root / "build/k2-libraries"), str(root / "build/k2")], check=True)
    return root / "build/k2", scripts / "LICENSE"


def build():
    page = root / "build/dist/wasmJs/productionExecutable"
    for needed, task in ((page / "index.html", "wasmJsBrowserDistribution"), (root / "build/k2-libraries/stdlib.klib", "k2Libraries")):
        if not needed.exists():
            raise SystemExit(f"Run {task} first")
    k2, licence = stage_k2()
    out = root / "build/site"
    shutil.rmtree(out, ignore_errors=True)
    shutil.copytree(page, out, ignore=shutil.ignore_patterns("*.map"))
    shutil.copytree(k2, out / "k2", ignore=shutil.ignore_patterns("licences"))
    shutil.copytree(k2 / "licences", out / "licences")
    shutil.copyfile(licence, out / "licences/dittocode.txt")
    shutil.copyfile(root.parent / "LICENSE", out / "licences/kotl.txt")
    shutil.copyfile(root / "apache-2.0.txt", out / "licences/apache-2.0.txt")
    (out / "licences/README.txt").write_text(LICENCES, encoding="utf-8")
    (out / "robots.txt").write_text("User-agent: *\nDisallow: /\n")
    index = out / "index.html"
    text = index.read_text(encoding="utf-8")
    if text.count(SCRIPT) != 1:
        raise SystemExit("The page's index.html is not the one this script adds the compiler to")
    index.write_text(text.replace(SCRIPT, K2_SCRIPTS + SCRIPT), encoding="utf-8")
    print(out)


def deploy(directory, project, site):
    token = subprocess.run("gcloud auth print-access-token", shell=True, check=True, capture_output=True, text=True).stdout.strip()

    def call(method, url, body=None, raw=None):
        data = raw if raw is not None else json.dumps(body or {}).encode()
        request = urllib.request.Request(url, data=data, method=method, headers={
            "Authorization": f"Bearer {token}", "x-goog-user-project": project,
            "Content-Type": "application/octet-stream" if raw is not None else "application/json"})
        with urllib.request.urlopen(request, timeout=600) as response:
            answer = response.read()
        return json.loads(answer) if answer.strip().startswith(b"{") else {}

    # Hosting takes each file gzipped, named by the hash of those bytes, and asks only for those it does not hold.
    base = Path(directory)
    with ThreadPoolExecutor() as pool:
        paths = [file for file in base.rglob("*") if file.is_file()]
        zipped = list(pool.map(lambda file: gzip.compress(file.read_bytes(), 9, mtime=0), paths))
    held = {hashlib.sha256(data).hexdigest(): data for data in zipped}
    files = {"/" + file.relative_to(base).as_posix(): hashlib.sha256(data).hexdigest() for file, data in zip(paths, zipped)}
    if "/index.html" not in files:
        raise SystemExit(f"{base} is no page")
    version = call("POST", f"{API}/sites/{site}/versions", {"config": SERVED_AS})["name"]
    asked = call("POST", f"{API}/{version}:populateFiles", {"files": files})
    wanted = asked.get("uploadRequiredHashes", [])
    with ThreadPoolExecutor(8) as pool:
        list(pool.map(lambda name: call("POST", f"{asked['uploadUrl']}/{name}", raw=held[name]), wanted))
    call("PATCH", f"{API}/{version}?update_mask=status", {"status": "FINALIZED"})
    call("POST", f"{API}/sites/{site}/releases?versionName={version}")
    print(f"Deployed {len(files)} files ({len(wanted)} new, {sum(map(len, held.values())) / 1e6:.0f} MB in all): https://{site}.web.app")


if sys.argv[1:] == ["build"]:
    build()
elif len(sys.argv) == 5 and sys.argv[1] == "deploy":
    deploy(*sys.argv[2:])
else:
    raise SystemExit(__doc__)
