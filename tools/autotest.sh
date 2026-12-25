#!/usr/bin/env bash
# Scripted in-game test of the Vantage (DH fork) Fabric build: ./tools/autotest.sh 26.3 [iris] [seedgen] [portals]
# Boots the dev client on a virtual display with software GL, makes a fresh world, flies, takes
# 4 screenshots, logs fps + DH F3 stats, quits; then prints errors from the log.
# seedgen: also loads the Distant Horizons SeedGen addon (ARR, fetched from Modrinth, never committed).
# VANTAGE_FLY=true: jump into far, coarse terrain and take 4 screenshots 25 s apart (LODs must sharpen, not stay as slabs).
# VANTAGE_REUSE=true: reopen the world from the last run, stand still, take 4 screenshots (e.g. run 1 with seedgen, run 2 without).
# VANTAGE_AB=true: frozen scene, 3 poses x shots A A B A toggling vantage.noFaceCull; check with tools/pixdiff.py <screenshots dir>; use a settled world (run twice, second with VANTAGE_REUSE=true).
# portals: also loads Immersive Portals: Updated (26.3 only) and sets VANTAGE_PORTALS=true: light a 30x6 nether portal,
#   look, place a block and walk through it and back; logs VANTAGE-AUTOTEST PASS/FAIL per check.
# iris: also loads Sodium + Iris + the Bliss shader pack from Modrinth.
set -u
MC=${1:-26.3}; shift || true
IRIS=0; SEEDGEN=0; PORTALS=0; unset VANTAGE_PORTALS LOADER
for a in "$@"; do [ "$a" = iris ] && IRIS=1; [ "$a" = seedgen ] && SEEDGEN=1; [ "$a" = portals ] && PORTALS=1; done
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT/vantage-dh"
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
R=run/client
[ "${VANTAGE_REUSE:-false}" = true ] || rm -rf $R/saves/vantage-test*
rm -rf $R/logs/latest.log $R/screenshots $R/mods/*.jar $R/shaderpacks $R/config/iris.properties $R/config/DistantHorizons.toml
mkdir -p $R/mods $R/config; touch $R/options.txt
# VANTAGE_TOML=<file>: start from this DH config instead of defaults (A/B of render settings)
[ -n "${VANTAGE_TOML:-}" ] && cp "$VANTAGE_TOML" $R/config/DistantHorizons.toml
pgrep -f "Xvfb :99" >/dev/null || (Xvfb :99 -screen 0 1280x720x24 >/dev/null 2>&1 &)
sleep 1
# Skip the first-launch accessibility screen and the menu blur (slow on software GL).
for kv in onboardAccessibility:false menuBackgroundBlurriness:0; do k=${kv%%:*}; grep -q "^$k:" $R/options.txt && sed -i "s/^$k:.*/$kv/" $R/options.txt || echo "$kv" >> $R/options.txt; done

# fetch <project> <loader filter or empty> -> prints cached path of newest file for $MC
fetch() {
	local q="game_versions=%5B%22$MC%22%5D"; [ -n "$2" ] && q="$q&loaders=%5B%22$2%22%5D"
	local url; url=$(curl -sf -A vantage-autotest "https://api.modrinth.com/v2/project/$1/version?$q" | python3 -c "import json,sys;d=json.load(sys.stdin);f=[x for x in d[0]['files'] if x['primary']] or d[0]['files'];print(f[0]['url'])") || return 1
	local out="$ROOT/.modcache/$(basename "$url")"
	mkdir -p "$ROOT/.modcache"; [ -f "$out" ] || curl -sfL -A vantage-autotest -o "$out" "$url" || return 1
	echo "$out"
}
if [ $IRIS = 1 ]; then
	S=$(fetch sodium fabric) && I=$(fetch iris fabric) || { echo "iris/sodium not on Modrinth for $MC"; exit 1; }
	B=$(fetch bliss-shader iris) || { echo "bliss not on Modrinth for $MC"; exit 1; }
	cp "$S" "$I" $R/mods/; mkdir -p $R/shaderpacks; cp "$B" $R/shaderpacks/
	printf 'enableShaders=true\nshaderPack=%s\n' "$(basename "$B")" > $R/config/iris.properties
fi
if [ $SEEDGEN = 1 ]; then
	G=$(fetch distant-horizons-seedgen fabric) || { echo "seedgen not on Modrinth for $MC"; exit 1; }
	cp "$G" $R/mods/
fi
if [ $PORTALS = 1 ]; then
	P=$(fetch immersive-portals-updated fabric) || { echo "immersive-portals-updated not on Modrinth for $MC"; exit 1; }
	cp "$P" $R/mods/
	echo '{"initialScreenShown":true,"enableUpdateNotification":false,"checkModInfoFromInternet":false}' > $R/config/immersive_portals.json
	export VANTAGE_PORTALS=true
	LOADER=-PfabricLoaderVer=0.20.1 # the mod's minimum
fi

# SDL's GLX path wants an sRGB visual Xvfb lacks; EGL works.
DISPLAY=:99 SDL_VIDEO_FORCE_EGL=1 timeout 900 ./gradlew fabric:runClient -PmcVer="$MC.0" -Pautotest=true ${LOADER:-} -Pmenushot=${VANTAGE_MENUSHOT:-false} --no-daemon -q >$R/autotest-gradle.log 2>&1
echo "exit $?"
L=$R/logs/latest.log
grep -E "VANTAGE-AUTOTEST" "$L"
echo "--- errors ---"
grep -nE "ERROR|Exception|GL error" "$L" | grep -vE "user properties|Realms|SoundSystem|profile|telemetry|minecraftservices|authlib|HttpURLConnection|nope.invalid" | head -40
ls $R/screenshots 2>/dev/null
