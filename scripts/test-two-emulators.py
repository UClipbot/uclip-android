"""Exercise TLS sync between two running AVDs using an ADB tunnel between their private networks."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
from urllib.parse import urlsplit, urlunsplit

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("host", help="receiving emulator serial")
parser.add_argument("client", help="connecting emulator serial")
args = parser.parse_args()
if args.host == args.client:
    parser.error("choose two different emulators")

root = Path(__file__).resolve().parent.parent
sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
adb = shutil.which("adb") or str(Path(sdk or Path.home() / "Android/Sdk") / "platform-tools/adb")
package = "uclip.app"
path = "files/sync-test-invite"


def run(serial, *command, **kwargs):
    return subprocess.run([adb, "-s", serial, *command], check=True, capture_output=True, **kwargs)


def instrument(serial, role):
    return [adb, "-s", serial, "shell", "am", "instrument", "-w", "-r",
            "-e", "class", package + ".SyncTest#exchange", "-e", "peerRole", role,
            f"{package}.test/{package}.UClipTestRunner"]


def check(output):
    if not re.search(r"OK \(1 test\)", output):
        raise RuntimeError(output.replace(invite, "[invite]") if invite else output)


subprocess.run([str(root / "gradlew"), ":app:assembleDebug", ":app:assembleDebugAndroidTest"], cwd=root, check=True)
for serial in (args.host, args.client):
    for apk in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
        run(serial, "install", "-r", "-t", str(root / "app/build/outputs/apk" / apk))
    run(serial, "shell", "run-as", package, "rm", "-f", path)

host = subprocess.Popen(instrument(args.host, "host"), stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
port = None
invite = ""
try:
    for _ in range(240):
        if host.poll() is not None:
            raise RuntimeError("receiver stopped before opening the session")
        result = subprocess.run([adb, "-s", args.host, "exec-out", "run-as", package, "cat", path], capture_output=True)
        if result.returncode == 0 and result.stdout.startswith(b"uclip://"):
            invite = result.stdout.decode().strip()
            break
        time.sleep(.25)
    if not invite:
        raise RuntimeError("receiver did not publish an invitation")
    uri = urlsplit(invite)
    port = run(args.host, "forward", "tcp:0", "tcp:" + str(uri.port)).stdout.decode().strip()
    forwarded = urlunsplit((uri.scheme, "10.0.2.2:" + port, uri.path, "", uri.fragment))
    run(args.client, "shell", "run-as", package, "mkdir", "-p", "files")
    run(args.client, "shell", "run-as", package, "sh", "-c", "'cat > " + path + "'", input=forwarded.encode())
    client = subprocess.run(instrument(args.client, "client"), capture_output=True, timeout=75, text=True, check=True)
    check(client.stdout)
    check(host.communicate(timeout=40)[0])
    print("Two AVDs converged on the same 100 records. Repeat sync transferred 0 bodies.")
finally:
    if port:
        run(args.host, "forward", "--remove", "tcp:" + port)
    for serial in (args.host, args.client):
        run(serial, "shell", "run-as", package, "rm", "-f", path)
    if host.poll() is None:
        host.terminate()
        host.wait(timeout=10)
