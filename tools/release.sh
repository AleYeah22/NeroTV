#!/bin/sh
# Builds the three release APKs, signed with the release key from local.properties, and
# publishes them as a GitHub release named after the app version (versionName in app/build.gradle.kts).
#
#   tools/release.sh            build, then create the release v<version> with the APKs
#   tools/release.sh --build    build only (APKs end up in dist/)
#
# The in-app updater looks for assets named NeroTV-v<version>-tv.apk, -tablet.apk and
# -tablet-offline.apk on the latest release, so keep these names.
set -eu
cd "$(dirname "$0")/.."

REPO=AleYeah22/NeroTV
VERSION=$(sed -n 's/^ *versionName = "\(.*\)"/\1/p' app/build.gradle.kts)
[ -n "$VERSION" ] || { echo "versionName not found in app/build.gradle.kts" >&2; exit 1; }
grep -q '^nerotv.keystore=' local.properties 2>/dev/null \
    || { echo "No release key in local.properties (nerotv.keystore=…): see README" >&2; exit 1; }

if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
    JAVA_HOME=$(/usr/libexec/java_home -v 17+ 2>/dev/null || true)
    export JAVA_HOME
fi

./gradlew assembleRelease

rm -rf dist
mkdir dist
cp app/build/outputs/apk/tvOnline/release/app-tv-online-release.apk "dist/NeroTV-v$VERSION-tv.apk"
cp app/build/outputs/apk/tabletOnline/release/app-tablet-online-release.apk "dist/NeroTV-v$VERSION-tablet.apk"
cp app/build/outputs/apk/tabletOffline/release/app-tablet-offline-release.apk "dist/NeroTV-v$VERSION-tablet-offline.apk"
ls -l dist

[ "${1:-}" = "--build" ] && exit 0

gh release create "v$VERSION" dist/*.apk --repo "$REPO" --title "NeroTV v$VERSION" --generate-notes
