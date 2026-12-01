#!/usr/bin/env bash
# Builds the Linux installers of Server Haven. Run it on a Linux machine (jpackage can only make a Linux package on Linux);
# the GitHub workflow .github/workflows/linux-installer.yml runs it for every release.
#
#   installer/build-linux.sh [--type auto|all|deb|rpm|tar[,...]] [--version 1.2.0] [--jdk DIR] [--out DIR] [--maintainer "Name <mail>"]
#
# What it makes (into out/installer unless --out says otherwise):
#   serverhaven_<version>-1_<arch>.deb      Debian, Ubuntu, Linux Mint, Pop!_OS ...   sudo apt install ./serverhaven_*.deb
#   serverhaven-<version>-1.<arch>.rpm      Fedora, openSUSE, RHEL ...                sudo dnf install ./serverhaven-*.rpm
#   ServerHaven-<version>-linux-<arch>.tar.gz   any distribution: unpack anywhere and run bin/ServerHaven (no menu entry)
#
# Like the Windows installer, the packages carry their own Java runtime, so nothing has to be installed or kept up to date
# separately. The runtime holds every standard Java module (not just the ones the window needs) because Server Haven also
# uses it to run Minecraft servers. The .deb and .rpm install to /opt/serverhaven, add an entry to the applications menu and
# list the system libraries a Java window needs (jpackage works those out from the machine it runs on, so build the .deb on
# Debian/Ubuntu and the .rpm on Fedora).
#
# Needs JDK 26 or newer (javac, jar, jlink, jpackage). The .deb also needs dpkg-deb and fakeroot, the .rpm needs rpmbuild.
# With the default "--type auto" it makes whatever the tools on this machine allow (the .tar.gz always).
#
# Releasing a new version: see installer/RELEASING.md. The number comes from src/serverhaven/core/version.txt.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT/src"
OUT="$ROOT/out/installer"
APP_NAME="ServerHaven"
PACKAGE_NAME="serverhaven"

VERSION=""
JDK=""
TYPES="auto"
MAINTAINER=""

die() {
    echo "build-linux.sh: $*" >&2
    exit 1
}

usage() {
    sed -n '2,/^$/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

while [ $# -gt 0 ]; do
    case "$1" in
        --version) [ $# -ge 2 ] || die "--version needs a value"; VERSION="$2"; shift 2 ;;
        --jdk) [ $# -ge 2 ] || die "--jdk needs a folder"; JDK="$2"; shift 2 ;;
        --type) [ $# -ge 2 ] || die "--type needs a value"; TYPES="$2"; shift 2 ;;
        --out) [ $# -ge 2 ] || die "--out needs a folder"; OUT="$2"; shift 2 ;;
        --maintainer) [ $# -ge 2 ] || die "--maintainer needs a value"; MAINTAINER="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; die "unknown option: $1" ;;
    esac
done
# The script changes folder while it works, so folders given on the command line have to be absolute.
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
WORK="$OUT/work-linux"
if [ -n "$JDK" ] && [ -d "$JDK" ]; then
    JDK="$(cd "$JDK" && pwd)"
fi

# --- the version --------------------------------------------------------------------------------------------------------
# version.txt is the one place the version lives (the Windows installer, the jar and the program's own idea of its version
# all come from it; the program compares it with the newest release on GitHub to decide whether there is an update).
FILE_VERSION="$(tr -d '[:space:]' < "$SRC/serverhaven/core/version.txt")"
[ -n "$VERSION" ] || VERSION="$FILE_VERSION"
# The same rule as the Windows installer, so one release is the same number everywhere.
if ! [[ "$VERSION" =~ ^([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,5})$ ]] || [ "${BASH_REMATCH[1]}" -gt 255 ] || [ "${BASH_REMATCH[2]}" -gt 255 ] || [ "${BASH_REMATCH[3]}" -gt 65535 ]; then
    die "the version '$VERSION' isn't three numbers like 1.2.0 (the first two at most 255, the last at most 65535)."
fi
if [ "$VERSION" != "$FILE_VERSION" ]; then
    echo "Warning: version.txt says $FILE_VERSION but this build is $VERSION. Change version.txt too, or the next build from the source will report $FILE_VERSION." >&2
fi

# --- which packages ------------------------------------------------------------------------------------------------------
have() { command -v "$1" >/dev/null 2>&1; }
can_deb() { have dpkg-deb && have fakeroot; }
can_rpm() { have rpmbuild; }

want_deb=0
want_rpm=0
want_tar=0
IFS=',' read -r -a requested <<< "$TYPES"
for t in "${requested[@]}"; do
    case "$t" in
        auto)
            if can_deb; then want_deb=1; fi
            if can_rpm; then want_rpm=1; fi
            want_tar=1 ;;
        all) want_deb=1; want_rpm=1; want_tar=1 ;;
        deb) want_deb=1 ;;
        rpm) want_rpm=1 ;;
        tar) want_tar=1 ;;
        *) die "unknown --type '$t' (use auto, all, deb, rpm or tar)" ;;
    esac
done
if [ "$want_deb" = 1 ] && ! can_deb; then
    die "a .deb needs dpkg-deb and fakeroot (on Debian or Ubuntu: sudo apt install dpkg-dev fakeroot)."
fi
if [ "$want_rpm" = 1 ] && ! can_rpm; then
    die "an .rpm needs rpmbuild (on Fedora: sudo dnf install rpm-build; on Debian or Ubuntu: sudo apt install rpm)."
fi
if [ "$want_deb$want_rpm$want_tar" = "000" ]; then
    die "nothing to build."
fi

# --- find a JDK ---------------------------------------------------------------------------------------------------------
is_jdk() {
    [ -n "${1:-}" ] && [ -x "$1/bin/javac" ] && [ -x "$1/bin/jar" ] && [ -x "$1/bin/jlink" ] && [ -x "$1/bin/jpackage" ] && [ -x "$1/bin/java" ]
}
if [ -z "$JDK" ]; then
    candidates=()
    if [ -n "${JAVA_HOME:-}" ]; then
        candidates+=("$JAVA_HOME")
    fi
    if have javac; then
        javac_path="$(readlink -f "$(command -v javac)")"
        candidates+=("$(dirname "$(dirname "$javac_path")")")
    fi
    for d in "$HOME"/.jdks/* "$HOME"/.sdkman/candidates/java/* /usr/lib/jvm/*; do
        if [ -d "$d" ]; then
            candidates+=("$d")
        fi
    done
    for c in ${candidates[@]+"${candidates[@]}"}; do
        if is_jdk "$c"; then
            JDK="$c"
            break
        fi
    done
fi
is_jdk "$JDK" || die "no JDK found. Pass --jdk <folder of a JDK 26 or newer> (it must contain bin/javac, bin/jlink and bin/jpackage)."
JAVA_MAJOR="$(sed -n 's/^JAVA_VERSION="\{0,1\}\([0-9][0-9]*\).*/\1/p' "$JDK/release" | head -n 1)"
if [ -z "$JAVA_MAJOR" ] || [ "$JAVA_MAJOR" -lt 26 ]; then
    die "the JDK at $JDK is Java ${JAVA_MAJOR:-?}; Server Haven is built with Java 26 or newer."
fi
echo "Using the JDK at $JDK (Java $JAVA_MAJOR)"

KEY_FILE="$SRC/serverhaven/core/curseforge.key"
if [ ! -f "$KEY_FILE" ]; then
    echo "Warning: $KEY_FILE is missing, so this build has no built-in CurseForge key (importing CurseForge modpacks will not work)." >&2
fi

# --- start clean --------------------------------------------------------------------------------------------------------
rm -rf "$WORK"
mkdir -p "$WORK/classes" "$WORK/input"

# --- the program --------------------------------------------------------------------------------------------------------
echo "Compiling..."
cd "$SRC"
mapfile -t java_files < <(find . -name '*.java' | sort)
"$JDK/bin/javac" -encoding UTF-8 -d "$WORK/classes" "${java_files[@]}"
# Everything that isn't source goes into the jar too (the logo, version.txt and the built-in CurseForge key).
find . -type f ! -name '*.java' -exec cp --parents '{}' "$WORK/classes/" \;
# The program reads its version from the jar when it isn't run by the installed launcher: make that the one being built.
printf '%s\n' "$VERSION" > "$WORK/classes/serverhaven/core/version.txt"
"$JDK/bin/jar" --create --file "$WORK/input/ServerHaven.jar" --main-class Main -C "$WORK/classes" .
cd "$ROOT"

# --- the Java runtime that ships with it --------------------------------------------------------------------------------
# Every module a normal Java runtime has, minus the developer tools. Minecraft servers (and the Forge and Fabric installers)
# run on this runtime when its version fits, and they need more than the window does (java.sql, zip file systems, TLS
# curves, ...), so nothing is trimmed to what the window alone uses. The list is the Windows one; modules that only exist
# on Windows (jdk.crypto.mscapi) are left out because the Linux JDK doesn't have them.
echo "Building the Java runtime..."
available="$("$JDK/bin/java" --list-modules | tr -d '\r' | sed 's/@.*//')"
modules=""
for m in java.se jdk.accessibility jdk.attach jdk.charsets jdk.crypto.cryptoki jdk.crypto.ec jdk.crypto.mscapi \
        jdk.dynalink jdk.httpserver jdk.jartool jdk.jcmd jdk.jdwp.agent jdk.jfr jdk.localedata jdk.management \
        jdk.management.agent jdk.management.jfr jdk.naming.dns jdk.naming.rmi jdk.net jdk.nio.mapmode jdk.sctp \
        jdk.security.auth jdk.security.jgss jdk.unsupported jdk.unsupported.desktop jdk.xml.dom jdk.zipfs; do
    if printf '%s\n' "$available" | grep -qx "$m"; then
        modules="${modules:+$modules,}$m"
    elif [ "$m" = "java.se" ]; then
        die "the JDK at $JDK has no java.se module."
    else
        echo "  (this JDK has no $m, leaving it out)"
    fi
done
"$JDK/bin/jlink" --add-modules "$modules" --output "$WORK/runtime" --strip-debug --no-header-files --no-man-pages --compress zip-6

# --- the packages -------------------------------------------------------------------------------------------------------
common=(
    --name "$APP_NAME"
    --app-version "$VERSION"
    --vendor "Server Haven"
    --description "Build, run and manage Minecraft servers from one window"
    --icon "$SRC/serverhaven/ui/logo.png"
    --input "$WORK/input"
    --main-jar ServerHaven.jar
    --main-class Main
    --runtime-image "$WORK/runtime"
)
linux_package=(--linux-package-name "$PACKAGE_NAME" --linux-shortcut)
mkdir -p "$OUT"
built=()

if [ "$want_deb" = 1 ]; then
    echo "Packaging the .deb..."
    extra=()
    if [ -n "$MAINTAINER" ]; then
        extra+=(--linux-deb-maintainer "$MAINTAINER")
    fi
    "$JDK/bin/jpackage" --type deb --dest "$WORK/deb" "${common[@]}" "${linux_package[@]}" ${extra[@]+"${extra[@]}"}
    for f in "$WORK"/deb/*.deb; do
        [ -f "$f" ] || die "jpackage didn't leave a .deb in $WORK/deb"
        mv -f "$f" "$OUT/"
        built+=("$OUT/$(basename "$f")")
    done
fi

if [ "$want_rpm" = 1 ]; then
    echo "Packaging the .rpm..."
    "$JDK/bin/jpackage" --type rpm --dest "$WORK/rpm" "${common[@]}" "${linux_package[@]}"
    for f in "$WORK"/rpm/*.rpm; do
        [ -f "$f" ] || die "jpackage didn't leave an .rpm in $WORK/rpm"
        mv -f "$f" "$OUT/"
        built+=("$OUT/$(basename "$f")")
    done
fi

if [ "$want_tar" = 1 ]; then
    echo "Packaging the portable folder..."
    "$JDK/bin/jpackage" --type app-image --dest "$WORK/app-image" "${common[@]}"
    [ -d "$WORK/app-image/$APP_NAME" ] || die "jpackage didn't leave the program folder in $WORK/app-image"
    tarball="$OUT/ServerHaven-$VERSION-linux-$(uname -m).tar.gz"
    tar -C "$WORK/app-image" -czf "$tarball" "$APP_NAME"
    built+=("$tarball")
fi

echo
echo "Done:"
for f in "${built[@]}"; do
    printf '  %s (%s)\n' "$f" "$(du -h "$f" | cut -f1)"
done
echo "To publish them: attach them to the GitHub release v$VERSION (installer/RELEASING.md)."
