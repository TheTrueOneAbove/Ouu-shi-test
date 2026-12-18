#!/usr/bin/env bash
# Baseline: stock Distant Horizons + the SeedGen addon in a plain Fabric client (portablemc), no Vantage.
# ./tools/stock-seedgen.sh <dh-version e.g. 3.3.3, or a local DH/Vantage jar path> [mc 26.3] [seconds 240]
# Needs one autotest run first (it reuses that world save). Jars go to .modcache (never committed).
# Prints SeedGen/DH log lines and the DH database size after the run; screenshot in $MC_DIR/screenshots.
set -u
DHV=${1:-3.3.3}; MC=${2:-26.3}; SECS=${3:-240}
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MC_DIR=${MC_DIR:-/tmp/vantage-stock-mc}
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
mr() { # mr <project> <version_number or empty> -> cached jar path
	local q="game_versions=%5B%22$MC%22%5D&loaders=%5B%22fabric%22%5D"
	local url; url=$(curl -sf -A vantage-autotest "https://api.modrinth.com/v2/project/$1/version?$q" | python3 -c "
import json,sys;want=sys.argv[1];d=json.load(sys.stdin)
v=[x for x in d if not want or x['version_number'].startswith(want)][0]
f=[x for x in v['files'] if x['primary']] or v['files'];print(f[0]['url'])" "$2") || return 1
	local out="$ROOT/.modcache/$(basename "$url")"; [ -f "$out" ] || curl -sfL -A vantage-autotest -o "$out" "$url" || return 1
	echo "$out"
}
rm -rf "$MC_DIR/mods" "$MC_DIR/saves" "$MC_DIR/logs" "$MC_DIR/screenshots" "$MC_DIR/config"; mkdir -p "$MC_DIR/mods" "$MC_DIR/saves"
DHJAR=$DHV; [ -f "$DHJAR" ] || DHJAR=$(mr distanthorizons "$DHV-$MC")
cp "$DHJAR" "$(mr distant-horizons-seedgen '')" "$(mr fabric-api '')" "$MC_DIR/mods/" || { echo "jar fetch failed"; exit 1; }
cp -r "$ROOT/vantage-dh/run/client/saves/vantage-test" "$MC_DIR/saves/"; rm -f "$MC_DIR/saves/vantage-test/session.lock"
find "$MC_DIR/saves" -iname "*DistantHorizons*" -exec rm -rf {} + 2>/dev/null
cp "$ROOT/vantage-dh/run/client/options.txt" "$MC_DIR/" 2>/dev/null
pgrep -f "Xvfb :99" >/dev/null || (Xvfb :99 -screen 0 1280x720x24 >/dev/null 2>&1 &); sleep 1
DISPLAY=:99 SDL_VIDEO_FORCE_EGL=1 timeout $((SECS + 240)) portablemc --main-dir "$MC_DIR" start "fabric:$MC" --jvm "$JAVA_HOME/bin/java" --jvm-arg=-Djava.awt.headless=true,-Xmx3G,-Dmixin.debug.verbose=true --join-world vantage-test >"$MC_DIR/pmc.log" 2>&1 &
PID=$!
# wait for the world, then idle, take one screenshot (F2) and quit
for i in $(seq 1 120); do grep -qE "Loaded [0-9]+ advancements|joined the game" "$MC_DIR/logs/latest.log" 2>/dev/null && break; sleep 2; done
# fly up and look over the land so LODs are in frame; one early shot (stand-in terrain), one at the end
sleep 8; X() { DISPLAY=:99 xdotool "$@"; }; X key t; sleep 1; X type "/gamemode spectator"; X key Return; sleep 2; X key t; sleep 1; X type "/tp @s ~ 200 ~ 0 15"; X key Return
sleep 25; X key F2; sleep "$SECS"; X key F2; sleep 3
kill $PID 2>/dev/null; pkill -f "main-dir $MC_DIR" 2>/dev/null; sleep 5; pkill -9 -f "java.*$MC_DIR" 2>/dev/null
L="$MC_DIR/logs/latest.log"
echo "--- seedgen/dh ---"; grep -iE "seedgen|seedrenderer|distant ?horizons.*(version|loaded)|chunks/sec" "$L" | cut -c1-260 | head -60
echo "--- errors ---"; grep -nE "ERROR|Exception" "$L" | grep -vE "authlib|Realms|SoundSystem|OpenAL|profile|telemetry|minecraftservices|yggdrasil|UnknownHost" | head -20
echo "--- seedgen mixins applied ---"; grep -c "seedrenderer.dh.mixins.json:" "$L"; grep -o "[A-Za-z]*StandIn[A-Za-z]*Mixin[^ ]*" "$L" | sort -u | head -3
echo "--- dh db ---"; find "$MC_DIR/saves" -iname "*.sqlite*" -exec ls -la {} \;
ls "$MC_DIR/screenshots" 2>/dev/null
