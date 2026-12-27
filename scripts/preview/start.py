"""Launch only the dedicated Pixel and loopback server, then supervise both."""

import fcntl
import hashlib
import http.client
import os
import shutil
import signal
import ssl
import subprocess as sp
import sys
import time
from contextlib import closing
from pathlib import Path

os.umask(0o077)
here = Path(__file__).resolve().parent
project = here.parents[1]
state = Path.home() / "Library/Application Support/AutoHealth/Preview"
state.mkdir(parents=True, exist_ok=True)
sdk = Path.home() / "Library/Android/sdk"
os.environ["ANDROID_HOME"] = str(sdk)
os.environ["JAVA_HOME"] = str(Path.home() / ".sdkman/candidates/java/17.0.19-tem")
adb = sdk / "platform-tools/adb"
avd = "AutoHealth_Pixel_8"
package = "dev.autohealth.personal.preview"
activity = package + "/dev.autohealth.app.MainActivity"
apk = state / "AutoHealth-preview.apk"
port = "5584"
serial = "emulator-" + port
server = emulator = None


def device(*args, timeout=12, check=True, **kwargs):
    return sp.run(
        [adb, "-s", serial, *args],
        capture_output=True,
        text=True,
        timeout=timeout,
        check=check,
        **kwargs,
    ).stdout.strip()


def system_ready():
    return device("shell", "getprop", "sys.boot_completed", check=False) == "1"


def is_pixel():
    return device("emu", "avd", "name", check=False).splitlines()[:1] == [avd]


def find_pixel():
    global serial
    devices = sp.check_output([adb, "devices"], text=True).splitlines()
    for line in devices:
        if line.startswith("emulator-") and line.endswith("\tdevice"):
            serial = line.split()[0]
            if is_pixel():
                return True
    serial = "emulator-" + port
    if any(line.startswith(serial + "\t") for line in devices):
        raise RuntimeError(f"{port} 端口已被其他模拟器占用，请先关闭占用该端口的设备。")
    return False


def open_app():
    device("shell", "am", "start", "-n", activity)


def build():
    print("正在编译 AutoHealth…")
    sp.run(
        [
            "./gradlew",
            "-I",
            str(here / "preview.gradle"),
            ":app:assembleDebug",
            "--console=plain",
        ],
        cwd=project / "android",
        check=True,
    )
    tmp = apk.with_suffix(".tmp")
    shutil.copyfile(
        project / "android/app/build/preview/outputs/apk/debug/app-debug.apk", tmp
    )
    tmp.replace(apk)


def wait_server():
    for _ in range(90):
        if server.poll() is not None:
            raise RuntimeError(f"本地服务启动失败。请查看 {state}/server.log")
        ca = state / "res/raw/preview_ca.pem"
        if ca.exists():
            try:
                ctx = ssl.create_default_context(cafile=str(ca))
                with closing(
                    http.client.HTTPSConnection(
                        "127.0.0.1", 18443, context=ctx, timeout=2
                    )
                ) as conn:
                    conn.request("GET", "/healthz")
                    if conn.getresponse().status == 200:
                        return
            except OSError:
                pass
        time.sleep(0.5)
    raise RuntimeError("等待本地 HTTPS 服务超时")


def run():
    global server, emulator
    lock = (state / "running.lock").open("w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        print("AutoHealth 已启动。请切换到模拟器窗口。")
        return
    print("1/3  正在启动本机测试库和 HTTPS 服务…")
    server = sp.Popen(
        [sys.executable, here / "server.py"],
        stdout=(state / "server.log").open("w"),
        stderr=sp.STDOUT,
    )
    wait_server()
    if (
        "--build" in sys.argv
        or not apk.exists()
        or (state / "res/raw/preview_ca.pem").stat().st_mtime > apk.stat().st_mtime
    ):
        build()
    print("2/3  正在启动 Pixel 8 · Android 15，请稍候…")
    sp.run([adb, "start-server"], check=True)
    if not find_pixel():
        emulator = sp.Popen(
            [
                sdk / "emulator/emulator",
                "-avd",
                avd,
                "-port",
                port,
                "-no-metrics",
                "-no-boot-anim",
                "-no-snapshot",
                "-timezone",
                "Asia/Shanghai",
                "-no-audio",
                "-gpu",
                "auto",
            ],
            stdout=(state / "emulator.log").open("w"),
            stderr=sp.STDOUT,
        )
    for _ in range(150):
        if emulator and emulator.poll() is not None:
            raise RuntimeError(f"模拟器未能启动。请查看 {state}/emulator.log")
        if system_ready():
            break
        time.sleep(1)
    else:
        raise RuntimeError("等待 Android 启动超时")
    if not is_pixel():
        raise RuntimeError("设备名称与专用模拟器不符，已取消安装。")
    print("3/3  正在打开 AutoHealth…")
    device("reverse", "tcp:18443", "tcp:18443")
    device("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    device("shell", "wm", "dismiss-keyguard", check=False)
    path = device("shell", "pm", "path", package, check=False)
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    if not path or not device(
        "shell", "sha256sum", path.splitlines()[0].removeprefix("package:"), check=False
    ).startswith(digest):
        result = device("install", "-r", str(apk), timeout=120)
        if "Success" not in result:
            raise RuntimeError("安装 AutoHealth 失败 " + result)
    device("shell", "am", "force-stop", package)
    device(
        "shell",
        f"run-as {package} sh -c 'mkdir -p files && cat > files/preview-login'",
        input=(state / "demo.password").read_text(),
    )
    open_app()
    print(
        "AutoHealth 已打开。首次同步需要几秒钟。\n请保留此终端窗口。关闭模拟器即可停止本地服务，数据会保留。"
    )
    while server.poll() is None:
        if emulator:
            if emulator.poll() is not None:
                break
        elif device("get-state", check=False) != "device":
            break
        time.sleep(2)
    if server.poll() is not None:
        raise RuntimeError(f"本地服务已退出，请查看 {state}/server.log")


def stop(*args):
    raise KeyboardInterrupt


if __name__ == "__main__":
    signal.signal(signal.SIGHUP, stop)
    signal.signal(signal.SIGTERM, stop)
    try:
        run()
    except KeyboardInterrupt:
        pass
    finally:
        if emulator and emulator.poll() is None:
            emulator.terminate()
        if server and server.poll() is None:
            server.terminate()
            server.wait(timeout=15)
        if server:
            print("本地服务已停止。")
