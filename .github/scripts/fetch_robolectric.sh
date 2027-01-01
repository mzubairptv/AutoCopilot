#!/bin/sh
# Robolectric's Android jar into the local Maven repository, with retries and a checksum: its own downloader does not
# retry, and one failed fetch fails every host render test.
set -eu
v=15-robolectric-13954326-i7; n=android-all-instrumented; d="$HOME/.m2/repository/org/robolectric/$n/$v"
mkdir -p "$d"
for f in "$n-$v.pom" "$n-$v.pom.sha512" "$n-$v.jar" "$n-$v.jar.sha512"; do
  [ -s "$d/$f" ] || curl -sSfL --retry 8 --retry-all-errors --retry-delay 10 -o "$d/$f" "https://repo1.maven.org/maven2/org/robolectric/$n/$v/$f"
done
echo "$(cut -c1-128 "$d/$n-$v.jar.sha512")  $d/$n-$v.jar" | sha512sum -c
