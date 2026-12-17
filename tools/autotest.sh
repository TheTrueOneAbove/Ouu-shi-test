#!/usr/bin/env bash
# Scripted in-game test of a Fabric build: ./tools/autotest.sh 26.3   (or 26.2)
# Boots the dev client on a virtual display with software GL, makes a fresh world, flies, takes
# 4 screenshots into run/screenshots/, logs Vantage stats, quits; then prints errors from the log.
set -u
MC=${1:-26.3}
cd "$(dirname "$0")/.."
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64  # loom needs 25
rm -rf run/saves/vantage-test* run/screenshots
pgrep -f "Xvfb :99" >/dev/null || (Xvfb :99 -screen 0 1280x720x24 >/dev/null 2>&1 &)
sleep 1
# Skip the first-launch accessibility screen and the menu blur (slow on software GL).
mkdir -p run; touch run/options.txt
for kv in onboardAccessibility:false menuBackgroundBlurriness:0; do k=${kv%%:*}; grep -q "^$k:" run/options.txt && sed -i "s/^$k:.*/$kv/" run/options.txt || echo "$kv" >> run/options.txt; done
# SDL's GLX path wants an sRGB visual Xvfb lacks; EGL works.
DISPLAY=:99 SDL_VIDEO_FORCE_EGL=1 timeout 900 ./gradlew runClient -Pmc="$MC" -Pautotest=true --no-daemon -q >run/autotest-gradle.log 2>&1
echo "exit $?"
L=run/logs/latest.log
grep -E "VANTAGE-AUTOTEST|FarView" "$L"
echo "--- errors ---"
grep -nE "ERROR|Exception|GL error|at dev\.farview" "$L" | grep -vE "user properties|Realms|SoundSystem|profile|telemetry|minecraftservices|authlib|HttpURLConnection" | head -40
ls run/screenshots 2>/dev/null
