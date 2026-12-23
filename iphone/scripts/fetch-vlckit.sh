#!/usr/bin/env bash
# Downloads VideoLAN's MobileVLCKit (the RTSP player) into iphone/Vendor, once.
# The archive is the one VideoLAN publishes for CocoaPods; its checksum is verified before use.
set -euo pipefail

VERSION="3.7.5"
URL="https://download.videolan.org/pub/cocoapods/prod/MobileVLCKit-3.7.5-a213fd11-6de05adc.tar.xz"
SHA256="a76f7a6cfcde4209b56f943e6e18400659d8a7a93ff482f8b1d059468d11e6be"

vendor="$(cd "$(dirname "$0")/.." && pwd)/Vendor"
target="$vendor/MobileVLCKit.xcframework"
stamp="$vendor/MobileVLCKit.version"

if [ -d "$target" ] && [ "$(cat "$stamp" 2>/dev/null)" = "$VERSION" ]; then
  echo "MobileVLCKit $VERSION is already in $vendor"
  exit 0
fi

work="$(mktemp -d)"
trap 'rm -r "$work"' EXIT

echo "Downloading MobileVLCKit $VERSION (about 230 MB)..."
curl --fail --location --silent --show-error --output "$work/vlckit.tar.xz" "$URL"
echo "$SHA256  $work/vlckit.tar.xz" | shasum -a 256 --check --status || {
  echo "Checksum mismatch: the downloaded MobileVLCKit is not the expected file." >&2
  exit 1
}

tar -xJf "$work/vlckit.tar.xz" -C "$work"
mkdir -p "$vendor"
if [ -d "$target" ]; then rm -r "$target"; fi
mv "$work/MobileVLCKit-binary/MobileVLCKit.xcframework" "$target"
cp "$work/MobileVLCKit-binary/COPYING.txt" "$vendor/MobileVLCKit-COPYING.txt"
echo "$VERSION" > "$stamp"
echo "MobileVLCKit $VERSION is ready in $vendor"
