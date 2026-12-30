#!/usr/bin/env bash
# Builds tools/androidx-shim/repo: a tiny local Maven repo holding the JVM jars of
# androidx.annotation and androidx.collection compiled from AOSP source (Apache-2.0).
#
# Why: Compose Multiplatform's desktop artifacts depend on these two AndroidX libraries, which are
# published ONLY on Google Maven (dl.google.com). Where Google Maven is unreachable, the build uses
# this shim instead (settings.gradle.kts adds it only when the Android switch is OFF). With Google
# Maven available (CI, a normal laptop) the shim is never consulted.
#
# Usage: scripts/build-androidx-shim.sh            (idempotent; ~2 minutes)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SHIM="$ROOT/tools/androidx-shim"
REPO="$SHIM/repo"
# Two pinned androidx-main commits:
#  NEW (2026-12-28) for annotation + collection: compiles cleanly with Kotlin 2.5, ABI-compatible with 1.x.
#  OLD (2024-05-20) for lifecycle + arch core: the lifecycle 2.8.0 that Compose Multiplatform 1.6.11 was
#      built against, before lifecycle grew AndroidX tracing/savedstate dependencies.
AX_NEW="${AX_NEW:-34b658429029eba802803637f4054fb67fbaadf9}"
AX_OLD="${AX_OLD:-f7a1379af164b9e6f321a56f45c4f95a7bd37180}"
SHIM_VERSION="ledgerline-shim-1"
# shim module -> "commit-key AOSP module dir"
declare -A AOSP=(
  [annotation]="NEW annotation/annotation"
  [collection]="NEW collection/collection"
  [arch-core-common]="OLD arch/core/core-common"
  [lifecycle-common]="OLD lifecycle/lifecycle-common"
  [lifecycle-runtime]="OLD lifecycle/lifecycle-runtime"
  [lifecycle-viewmodel]="OLD lifecycle/lifecycle-viewmodel"
)

checkout() { # key commit -> prints work dir
  local key="$1" commit="$2" work="$SHIM/build/aosp-$1"
  if [ ! -d "$work/.git" ]; then
    rm -rf "$work"; mkdir -p "$work"
    git -C "$work" init -q
    git -C "$work" remote add origin https://github.com/androidx/androidx.git
    git -C "$work" config core.sparseCheckout true
  fi
  : > "$work/.git/info/sparse-checkout"
  for entry in "${AOSP[@]}"; do
    set -- $entry
    [ "$1" = "$key" ] || continue
    for ss in commonMain jvmMain desktopMain main; do echo "$2/src/$ss" >> "$work/.git/info/sparse-checkout"; done
  done
  if [ "$(git -C "$work" rev-parse HEAD 2>/dev/null || true)" != "$commit" ]; then
    git -C "$work" fetch -q --depth 1 --filter=blob:none origin "$commit" >&2
    git -C "$work" checkout -q FETCH_HEAD >&2
  else
    git -C "$work" read-tree -mu HEAD >&2
  fi
  echo "$work"
}
declare -A WORKDIR=( [NEW]="$(checkout NEW "$AX_NEW")" [OLD]="$(checkout OLD "$AX_OLD")" )

for mod in "${!AOSP[@]}"; do
  set -- ${AOSP[$mod]}
  src="${WORKDIR[$1]}/$2/src"; dst="$SHIM/$mod/src"
  rm -rf "$SHIM/$mod"; mkdir -p "$dst"
  for ss in commonMain jvmMain desktopMain main; do
    if [ -d "$src/$ss" ]; then cp -R "$src/$ss" "$dst/"; fi
  done
  # KGP compiles Java only from the target's own source set dir (src/desktopMain/java).
  if [ -d "$dst/jvmMain/java" ]; then
    mkdir -p "$dst/desktopMain/java"; cp -R "$dst/jvmMain/java/." "$dst/desktopMain/java/"; rm -rf "$dst/jvmMain/java"
  fi
  find "$dst" -name 'baseline-prof.txt' -delete
done

# Kotlin 2.x (K2) rejects the 2024 expect class for not declaring the members its actual overrides.
python3 - "$SHIM/lifecycle-runtime/src/commonMain/kotlin/androidx/lifecycle/LifecycleRegistry.kt" <<'PY'
import sys, pathlib
p = pathlib.Path(sys.argv[1]); s = p.read_text()
anchor = "    override var currentState: State\n"
add = ("    override fun addObserver(observer: LifecycleObserver)\n\n"
       "    override fun removeObserver(observer: LifecycleObserver)\n")
if add not in s:
    assert anchor in s, "LifecycleRegistry anchor not found"
    s = s.replace(anchor, anchor + "\n" + add, 1)
p.write_text(s)
j = p.parent.parent.parent.parent.parent / "jvmMain/kotlin/androidx/lifecycle/LifecycleRegistry.jvm.kt"
t = j.read_text()
for name in ("addObserver", "removeObserver"):
    t = t.replace("    override fun %s(" % name, "    actual override fun %s(" % name, 1)
j.write_text(t)
PY

( cd "$SHIM" && "$ROOT/gradlew" -q --no-configuration-cache assemble )

# Publish as plain POM-only Maven artifacts. Compose's desktop metadata asks for the -jvm names; the
# bare names are what other consumers ask for.
publish() { # group artifact version jar|"" deps-xml   (no jar = a pom-only alias)
  local g="$1" a="$2" v="$3" jar="$4" deps="${5:-}" packaging=jar
  local d="$REPO/${g//.//}/$a/$v"; mkdir -p "$d"
  if [ -n "$jar" ]; then cp "$jar" "$d/$a-$v.jar"; else packaging=pom; fi
  cat > "$d/$a-$v.pom" <<POM
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>$g</groupId><artifactId>$a</artifactId><version>$v</version><packaging>$packaging</packaging>
  <description>Ledgerline local shim built from AOSP androidx-main ($AX_NEW / $AX_OLD, Apache-2.0)</description>
  <dependencies>$deps</dependencies>
</project>
POM
}
dep() { echo "<dependency><groupId>$1</groupId><artifactId>$2</artifactId><version>$3</version></dependency>"; }

jar_of() { ls "$SHIM/$1"/build/libs/*.jar | grep -vE 'sources|metadata' | head -1; }
rm -rf "$REPO"
# One version per artifact: settings.gradle.kts pins every request for these groups to SHIM_VERSION.
# KMP consumers ask for the root name, older POMs for -jvm/-desktop names: those are pom-only aliases.
J=$SHIM_VERSION
publish androidx.annotation annotation-jvm "$J" "$(jar_of annotation)"
publish androidx.annotation annotation "$J" "" "$(dep androidx.annotation annotation-jvm "$J")"
publish androidx.collection collection-jvm "$J" "$(jar_of collection)" "$(dep androidx.annotation annotation-jvm "$J")$(dep org.jspecify jspecify 1.0.0)"
publish androidx.collection collection "$J" "" "$(dep androidx.collection collection-jvm "$J")"
publish androidx.arch.core core-common "$J" "$(jar_of arch-core-common)" "$(dep androidx.annotation annotation-jvm "$J")"
CO="$(dep org.jetbrains.kotlinx kotlinx-coroutines-core 1.8.0)"
publish androidx.lifecycle lifecycle-common-jvm "$J" "$(jar_of lifecycle-common)" "$(dep androidx.annotation annotation-jvm "$J")$CO"
publish androidx.lifecycle lifecycle-common "$J" "" "$(dep androidx.lifecycle lifecycle-common-jvm "$J")"
publish androidx.lifecycle lifecycle-runtime-desktop "$J" "$(jar_of lifecycle-runtime)" \
  "$(dep androidx.lifecycle lifecycle-common-jvm "$J")$(dep androidx.arch.core core-common "$J")$CO"
publish androidx.lifecycle lifecycle-runtime "$J" "" "$(dep androidx.lifecycle lifecycle-runtime-desktop "$J")"
publish androidx.lifecycle lifecycle-viewmodel-desktop "$J" "$(jar_of lifecycle-viewmodel)" "$(dep androidx.annotation annotation-jvm "$J")$CO"
publish androidx.lifecycle lifecycle-viewmodel "$J" "" "$(dep androidx.lifecycle lifecycle-viewmodel-desktop "$J")"
echo "AndroidX shim published to $REPO"
