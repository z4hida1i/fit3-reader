# SPDX-License-Identifier: Apache-2.0
"""phone/ -> build/Fit3-Reader.apk with the Android SDK tools alone (no Gradle, no downloads). `--test`: a separate APK with sim/android/TestActivity."""
import glob, os, re, shutil, subprocess, sys, tempfile, zipfile
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__))); P = os.path.join(ROOT, "phone"); OUT = os.path.join(tempfile.gettempdir(), "fit3-reader-phone")     # short: Windows limits path length
VER = open(os.path.join(ROOT, "VERSION")).read().strip(); EXE = ".exe" if os.name == "nt" else ""
SDK = os.environ.get("ANDROID_HOME") or os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk")
JDK = next((d for d in [os.environ.get("JAVA_HOME", "")] + glob.glob(r"C:\Program Files\Android\*\jbr") if os.path.exists(os.path.join(d, "bin", "javac" + EXE))), None) or sys.exit("no JDK found: set JAVA_HOME")
BT = os.path.join(SDK, "build-tools", "36.0.0"); JAR = os.path.join(SDK, "platforms", "android-36", "android.jar")
java = lambda t: os.path.join(JDK, "bin", t)


def run(*a, **k):
    r = subprocess.run(a, capture_output=True, text=True, **k)
    if r.returncode: sys.exit("%s failed:\n%s%s" % (os.path.basename(a[0]), r.stdout, r.stderr))
    if r.stderr.strip(): print(r.stderr.strip())
    return r.stdout


shutil.rmtree(OUT, ignore_errors=True); os.makedirs(os.path.join(OUT, "gen")); os.makedirs(os.path.join(OUT, "cls"))
run(os.path.join(BT, "aapt2" + EXE), "compile", "--dir", os.path.join(P, "res"), "-o", os.path.join(OUT, "res.zip"))
TEST = "--test" in sys.argv; MAN = os.path.join(P, "AndroidManifest.xml")
if TEST:
    m = open(MAN).read().replace("</application>", '<activity android:name=".TestActivity" android:exported="true"/></application>').replace("<application ", '<application android:debuggable="true" ')
    MAN = os.path.join(OUT, "AndroidManifest.xml"); open(MAN, "w").write(m)
run(os.path.join(BT, "aapt2" + EXE), "link", "-I", JAR, "--manifest", MAN, "--java", os.path.join(OUT, "gen"), "--min-sdk-version", "29", "--target-sdk-version", "35",
    "--version-code", str(int(VER.split(".")[0]) * 100 + int(VER.split(".")[1])), "--version-name", VER, "-o", os.path.join(OUT, "u.apk"), os.path.join(OUT, "res.zip"))
src = glob.glob(os.path.join(P, "src", "**", "*.java"), recursive=True) + glob.glob(os.path.join(OUT, "gen", "**", "*.java"), recursive=True)
if TEST: src.append(os.path.join(ROOT, "tools", "sim", "android", "TestActivity.java"))
run(java("javac"), "-encoding", "UTF-8", "-source", "11", "-target", "11", "-Xlint:-options", "-nowarn", "-classpath", JAR, "-d", os.path.join(OUT, "cls"), *src)
run(java("java"), "-cp", os.path.join(BT, "lib", "d8.jar"), "com.android.tools.r8.D8", "--release", "--min-api", "29", "--lib", JAR, "--output", OUT, *glob.glob(os.path.join(OUT, "cls", "**", "*.class"), recursive=True))
with zipfile.ZipFile(os.path.join(OUT, "u.apk"), "a", zipfile.ZIP_DEFLATED) as z: z.write(os.path.join(OUT, "classes.dex"), "classes.dex")
apk = os.path.join(OUT, "test.apk") if TEST else os.path.join(ROOT, "build", "Fit3-Reader.apk"); run(os.path.join(BT, "zipalign" + EXE), "-f", "4", os.path.join(OUT, "u.apk"), os.path.join(OUT, "a.apk"))
key = os.path.join(ROOT, "signing", "reader.jks")          # keep this file: only an APK signed with the same key can update the installed app
if not os.path.exists(key):
    os.makedirs(os.path.dirname(key), exist_ok=True)
    run(java("keytool"), "-genkeypair", "-keystore", key, "-alias", "reader", "-storepass", "android", "-keypass", "android", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=Fit3 Reader")
run(java("java"), "-jar", os.path.join(BT, "lib", "apksigner.jar"), "sign", "--ks", key, "--ks-pass", "pass:android", "--out", apk, os.path.join(OUT, "a.apk"))
print(run(java("java"), "-jar", os.path.join(BT, "lib", "apksigner.jar"), "verify", "--verbose", apk).splitlines()[0])
print(os.path.basename(apk) + ": %d bytes" % os.path.getsize(apk))
