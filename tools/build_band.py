# SPDX-License-Identifier: Apache-2.0
"""band/reader.c -> build/Reader.f3x with the Android NDK's clang (no ARM toolchain needed). Format code: f3x.py from fit3-toolkit."""
import glob, os, re, struct, subprocess, sys
HERE = os.path.dirname(os.path.abspath(__file__)); ROOT = os.path.dirname(HERE); sys.path.insert(0, HERE)
import f3x
from PIL import Image, ImageDraw
sdk = os.environ.get("ANDROID_HOME") or os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk")
BIN = sorted(glob.glob(os.path.join(sdk, "ndk", "*", "toolchains", "llvm", "prebuilt", "*", "bin")), key=lambda p: [int(x) for x in re.findall(r"ndk.(\d+)\.(\d+)", p)[0]])[-1]
OUT = os.path.join(ROOT, "build"); os.makedirs(OUT, exist_ok=True)


def run(tool, *a):
    r = subprocess.run([os.path.join(BIN, tool), *a], capture_output=True, text=True)
    if r.returncode: sys.exit("%s failed:\n%s%s" % (tool, r.stdout, r.stderr))
    if r.stderr.strip(): print(r.stderr)
    return r.stdout


def link(obj, base, tag):
    ld, elf, binf = (os.path.join(OUT, "r_%s.%s" % (tag, x)) for x in ("ld", "elf", "bin"))
    open(ld, "w").write("SECTIONS { . = %#x; .text : { *(.text .text.* .rodata .rodata.*) . = ALIGN(4); } .data : { *(.data .data.*) } .bss : { *(.bss .bss.* COMMON) } "
                        "/DISCARD/ : { *(.ARM.exidx*) *(.ARM.extab*) *(.comment) *(.note*) *(.ARM.attributes) } }\n" % base)
    run("ld.lld", "--gc-sections", "-u", "f3x_app", "-e", "f3x_app", "-T", ld, "-o", elf, obj)      # undefined symbols are errors
    for l in run("llvm-readelf", "-S", "-W", elf).splitlines():
        m = re.search(r"\] (\.data|\.bss|\.got|\.plt)\S*\s+\S+\s+\S+\s+\S+\s+(\S+)", l)
        if m and int(m[2], 16): sys.exit("the app must not have " + m[1])
    run("llvm-objcopy", "-O", "binary", "-j", ".text", elf, binf)
    sym = {p[2]: int(p[0], 16) for p in (l.split() for l in run("llvm-nm", elf).splitlines()) if len(p) == 3}
    return open(binf, "rb").read(), sym["f3x_app"]


def icon():
    S = 8; im = Image.new("L", (64 * S, 64 * S), 0); ink = Image.new("L", im.size, 0)
    ImageDraw.Draw(im).ellipse((0, 0, 64 * S - 1, 64 * S - 1), fill=255)
    d = ImageDraw.Draw(ink); d.rounded_rectangle((19 * S, 14 * S, 45 * S, 50 * S), 4 * S, fill=255)
    for y, x in ((22, 40), (28, 40), (34, 40), (40, 33)): d.rounded_rectangle((24 * S, y * S, x * S, int((y + 2.4) * S)), S, fill=0)
    disc = im.resize((64, 64), Image.LANCZOS); ink = ink.resize((64, 64), Image.LANCZOS)
    # palette: 0 transparent, 1..7 the disc's soft edge, 8..15 teal to white
    bg = (0x1f, 0x8a, 0x7a); pal = [(0, 0, 0, 0)] + [(*bg, round(255 * i / 8)) for i in range(1, 8)] + [tuple(round(b + (255 - b) * i / 7) for b in bg) + (255,) for i in range(8)]
    body = bytearray()
    for y in range(64):
        for x in range(0, 64, 2):
            v = []
            for q in (x, x + 1):
                a = disc.getpixel((q, y)); v.append(8 + round(ink.getpixel((q, y)) * 7 / 255) if a > 239 else round(a * 8 / 255) & 7)
            body.append(v[0] << 4 | v[1])
    return b"".join(bytes((b, g, r, a)) for r, g, b, a in pal) + bytes(body)


obj = os.path.join(OUT, "reader.o")
run("clang", "--target=thumbv7em-none-eabi", "-mcpu=cortex-m4", "-mthumb", "-mfloat-abi=soft", "-Oz", "-std=gnu11", "-Wall", "-Wextra", "-Werror", "-Wno-unused-parameter", "-Wno-unused-function",
    "-ffreestanding", "-fno-builtin", "-fno-pic", "-fno-stack-protector", "-fno-exceptions", "-ffunction-sections", "-fdata-sections", "-mno-unaligned-access", "-DF3X_BUILD", '-DRD_VERSION="%s"' % open(os.path.join(ROOT, "VERSION")).read().strip(),
    "-nostdinc", "-I" + os.path.join(ROOT, "band", "include"), "-isystem", glob.glob(os.path.join(BIN, "..", "lib", "clang", "*", "include"))[0], "-c", os.path.join(ROOT, "band", "reader.c"), "-o", obj)
(a, off), (b, _) = link(obj, f3x.LINK_BASE, "a"), link(obj, f3x.OTHER_BASE, "b")
if len(a) != len(b) or len(a) % 4 or len(a) > f3x.MAX_IMAGE: sys.exit("image is %d bytes, the limit is %d" % (len(a), f3x.MAX_IMAGE))
rel = []
for i in range(0, len(a), 4):
    if a[i:i + 4] != b[i:i + 4]:
        if struct.unpack_from("<I", b, i)[0] - struct.unpack_from("<I", a, i)[0] != f3x.OTHER_BASE - f3x.LINK_BASE: sys.exit("cannot relocate the word at %#x" % i)
        rel.append(i)
data = f3x.pack("Reader", a, off - f3x.LINK_BASE, rel, icon()); f3x.parse(data)
open(os.path.join(OUT, "Reader.f3x"), "wb").write(data)
print("Reader.f3x: %d bytes, image %d of %d, %d relocations, valid" % (len(data), len(a), f3x.MAX_IMAGE, len(rel)))
