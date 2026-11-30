#!/usr/bin/env bash
set -euo pipefail

MINECRAFT_VERSION="26.2"
VANILLA_ASSET="assets/minecraft/textures/entity/zombie/zombie.png"
OUTPUT="src/main/resources/bettermodel/zombie_base.png"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

curl -fsSL 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json' -o "$WORK/version-manifest.json"
VERSION_URL="$(jq -r --arg version "$MINECRAFT_VERSION" '.versions[] | select(.id == $version) | .url' "$WORK/version-manifest.json")"
test -n "$VERSION_URL" && test "$VERSION_URL" != "null"
curl -fsSL "$VERSION_URL" -o "$WORK/version.json"
CLIENT_URL="$(jq -r '.downloads.client.url' "$WORK/version.json")"
test -n "$CLIENT_URL" && test "$CLIENT_URL" != "null"
curl -fL "$CLIENT_URL" -o "$WORK/minecraft-client.jar"

mkdir -p "$(dirname "$OUTPUT")"
unzip -p "$WORK/minecraft-client.jar" "$VANILLA_ASSET" > "$OUTPUT.tmp"
python3 - "$OUTPUT.tmp" <<'PY'
from pathlib import Path
import sys

path = Path(sys.argv[1])
data = path.read_bytes()
signature = bytes.fromhex("89504e470d0a1a0a")
if not data.startswith(signature) or len(data) < 24:
    raise SystemExit("Downloaded vanilla zombie skin is not a valid PNG")
width = int.from_bytes(data[16:20], "big")
height = int.from_bytes(data[20:24], "big")
if (width, height) != (64, 64):
    raise SystemExit(f"Expected adult zombie skin to be 64x64, got {width}x{height}")
print(f"Verified official Minecraft 26.2 adult zombie skin: {width}x{height}, {len(data)} bytes")
PY
mv "$OUTPUT.tmp" "$OUTPUT"
sha256sum "$OUTPUT"
