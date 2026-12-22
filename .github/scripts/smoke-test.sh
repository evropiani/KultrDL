#!/usr/bin/env bash
# Runs the release APK on an emulator: yt-dlp must start, a shared link must
# open, play and download, and the app must not crash along the way.
set -u
APK=app/build/outputs/apk/release/app-x86_64-release.apk
PKG=app.kultr.dl
OUT=smoke
# A YouTube video, and yt-dlp's own Bandcamp test track in case YouTube turns this CI machine away.
LINKS=("https://www.youtube.com/watch?v=jNQXAC9IVRw" "https://youtube-dl.bandcamp.com/track/youtube-dl-test-song")
mkdir -p "$OUT"
failures=()
warnings=()

adb logcat -c
adb install -r "$APK"
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb logcat -v time > "$OUT/logcat.txt" 2>&1 &

log_has() { grep -q -E "$1" "$OUT/logcat.txt"; }
app_log() { grep -E "/KultrDL *\(|FATAL EXCEPTION|E/AndroidRuntime" "$OUT/logcat.txt" | grep -v uiautomator; }
screenshot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null || true; }
# Every window, top-most first, so dialogs (windows of their own) are included.
dump_ui() {
  adb shell rm -f /sdcard/ui.xml
  adb shell uiautomator dump --windows /sdcard/ui.xml >/dev/null 2>&1 || adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || return 1
  adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1 || return 1
}
# What the screen says, one text per line.
screen_text() { dump_ui && grep -o 'text="[^"]\+"' "$OUT/ui.xml" | sed 's/^text="//; s/"$//' ; }
# The bounds ("left top right bottom") of the first on-screen node whose attribute $1 is exactly $2,
# skipping nodes whose middle is at or below y=$TAP_ABOVE (see tap_scrolling).
find_node() {
  grep -o "$1=\"$2\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$OUT/ui.xml" \
    | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | paste - - - - \
    | awk -v max="${TAP_ABOVE:-100000}" '($2 + $4) / 2 < max { print; exit }'
}
# Tap the middle of the first on-screen node whose text is exactly $1.
tap_text() {
  dump_ui || return 1
  set -- $(find_node text "$1")
  [ $# -ge 4 ] || return 1
  adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
crashed() { log_has "FATAL EXCEPTION|ANR in $PKG"; }
# Tap the first on-screen node whose attribute $1 (content-desc, or resource-id for a Compose test tag) is exactly $2.
tap_attr() {
  dump_ui || return 1
  set -- $(find_node "$1" "$2")
  [ $# -ge 4 ] || return 1
  echo "      tap $(( ($1 + $3) / 2 )),$(( ($2 + $4) / 2 )) on [$1,$2][$3,$4]"
  adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
SIZE=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1)
W=${SIZE%x*}; H=${SIZE#*x}
# The server screens are filled in with typed keys, so the on-screen keyboard is switched off
# (see no_soft_keyboard): it would cover the page, and Back to close it can leave the page instead.
hide_keyboard() { sleep 1; }
no_soft_keyboard() {
  for ime in $(adb shell ime list -s | tr -d '\r'); do adb shell ime disable "$ime" >/dev/null; done
  echo "  on-screen keyboards left: $(adb shell ime list -s | tr -d '\r' | tr '\n' ' ')"
}
# Scroll the page down.
# (On this small screen the page's own buttons, the mini player and the tab bar take the bottom half.)
swipe_up() { adb shell input swipe $((W / 2)) $((H * 45 / 100)) $((W / 2)) $((H * 15 / 100)) 500; sleep 1; }
# Run a tap command, scrolling the page down until it finds its target. The mini player and the
# tab bar float over the bottom of the page, so a target down there is scrolled up first: a tap on
# it would land on them. (The last try takes it wherever it is, for a page too short to scroll.)
tap_scrolling() {
  for _ in 1 2 3 4 5 6; do TAP_ABOVE=$((H * ${TAP_PART:-75} / 100)) "$@" && return 0; swipe_up; done
  "$@"
}
# Fields scroll up further: the server page has its Test and Save buttons floating above the player.
type_into() { TAP_PART=62 tap_scrolling tap_attr resource-id "$1" || return 1; sleep 1; adb shell input text "$2"; sleep 1; hide_keyboard; }
# Replace what a field holds: to its end, delete back, type.
retype_into() {
  tap_scrolling tap_attr resource-id "$1" || return 1
  sleep 1
  adb shell input keyevent KEYCODE_MOVE_END
  adb shell input keyevent $(printf '67 %.0s' $(seq 1 30))
  sleep 1
  adb shell input text "$2"
  sleep 1
}
# Whether a node with this test tag is on the page, scrolling down to it.
see_attr_scrolling() { for _ in 1 2 3 4 5 6; do dump_ui && [ -n "$(find_node resource-id "$1")" ] && return 0; swipe_up; done; return 1; }
# Open a tab of the floating bar. While a search is open the bar shows a back button
# instead of the tabs, so go back (and bring the app forward again) until they show.
go_tab() {
  for _ in 1 2 3 4; do
    tap_attr content-desc "$1" && { sleep 2; return 0; }
    adb shell input keyevent 4
    sleep 2
    adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1
    sleep 2
  done
  return 1
}
wait_screen() { for _ in $(seq 1 "$2"); do screen_text | grep -q -E "$1" && return 0; sleep 2; done; return 1; }

echo "== Launch"
adb shell am start -W -n "$PKG/.MainActivity"
for _ in $(seq 1 120); do
  log_has "yt-dlp runs:|yt-dlp failed to start|yt-dlp doesn't run" && break
  sleep 2
done
screenshot 1-home
if log_has "yt-dlp runs:"; then echo "yt-dlp starts and runs"; else failures+=("yt-dlp did not start"); fi
# The app updates yt-dlp soon after it starts; test with the version people will have.
for _ in $(seq 1 45); do log_has "yt-dlp is now|yt-dlp update failed" && break; sleep 2; done
# The release build shows the live announcements (evropiani.com) over everything; close them, or the
# taps below land on the card.
for _ in 1 2 3 4 5; do tap_text "Close" || break; echo "Closed an announcement"; sleep 2; done

# Share $1 to the app and wait for its Play button (or an error on screen).
open_link() {
  adb shell am start -n "$PKG/.MainActivity" -a android.intent.action.SEND -t text/plain \
    --es android.intent.extra.TEXT "$1" >/dev/null
  for _ in $(seq 1 50); do
    sleep 3
    if tap_text "Play"; then return 0; fi
    if grep -q "Couldn.t open that link" "$OUT/ui.xml" 2>/dev/null; then return 1; fi
  done
  return 1
}

played_from=""
for link in "${LINKS[@]}"; do
  echo "== Share $link"
  if open_link "$link"; then
    echo "Opened; pressed Play"
    playing=0
    for _ in $(seq 1 30); do
      if log_has "KultrDL *\(.*Playing "; then playing=1; break; fi
      sleep 2
    done
    screenshot "play-$(basename "$link")"
    if [ "$playing" = 1 ]; then
      echo "Playing"
      played_from="$link"
      break
    fi
    echo "Playback did not start. On screen:"; screen_text | head -40
  else
    echo "The link did not open. On screen:"; screen_text | head -40
  fi
done

if [ -z "$played_from" ]; then
  failures+=("nothing played")
else
  [ "$played_from" = "${LINKS[0]}" ] || warnings+=("YouTube didn't play on this CI machine; Bandcamp did")
  echo "== Download"
  if tap_text "Download" || { sleep 2; tap_text "Download"; }; then
    saved=0
    for _ in $(seq 1 90); do
      if adb shell ls /sdcard/Music/KultrDL/ 2>/dev/null | grep -q -i "\.mp3"; then saved=1; break; fi
      if log_has "Download of .* failed"; then break; fi
      sleep 3
    done
    adb shell ls -l /sdcard/Music/KultrDL/ 2>/dev/null || true
    if [ "$saved" = 1 ]; then echo "Downloaded"; else failures+=("the download did not finish"); echo "On screen:"; screen_text | head -40; fi
  else
    failures+=("no Download button"); echo "On screen:"; screen_text | head -40
  fi
fi
# Servers: an SFTP server (OpenSSH in Docker) and an FTP server (pyftpdlib) run on this
# machine, which the emulator reaches as 10.0.2.2. Both are added through the app's own
# screens; a downloaded track is sent to the SFTP one, and a new download goes straight to FTP.
# Run one step of a flow; when it fails, say which and print what the screen holds.
step() {
  local what=$1
  shift
  echo "  - $what"
  "$@" && return 0
  echo "    FAILED: $what. Windows:"
  diag_windows
  echo "    On screen ($SIZE):"
  dump_ui && nodes | head -70 | sed 's/^/      /'
  return 1
}
# Every node that has a text, id or description, with its bounds and whether it is clickable or focused.
nodes() {
  python3 - "$OUT/ui.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    label = " ".join(f'{k}={n.get(k)!r}' for k in ("resource-id", "text", "content-desc") if n.get(k))
    if label:
        flags = "".join(c for c, k in (("C", "clickable"), ("F", "focused"), ("E", "enabled")) if n.get(k) == "true")
        print(n.get("bounds"), flags, n.get("class", "").split(".")[-1], label)
PY
}
# Tap the last text field on screen (in a dialog, its own field).
tap_last_field() {
  dump_ui || return 1
  local nums
  nums=$(grep -o 'class="android.widget.EditText"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' "$OUT/ui.xml" | tail -1 \
    | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ')
  set -- $nums
  [ $# -ge 4 ] || return 1
  adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
# Tap the first label (not a text field) whose text is exactly $1.
tap_label() {
  set -- $(grep -o "text=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$OUT/ui.xml" | grep 'class="android.widget.TextView"' | head -1 \
    | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ')
  [ $# -ge 4 ] || return 1
  adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
# Which window has focus (for diagnosis).
diag_windows() {
  adb shell dumpsys window | grep -E "mCurrentFocus" | head -1 | sed 's/^/      /'
}
dialog_open() { adb shell dumpsys window | grep -m1 mCurrentFocus | grep -q -v -E "KultrDLActivity|MainActivity"; }
# The folder dialog's field takes focus when it opens, and Done confirms it.
add_folder() {
  # Bring the folder buttons up the page, clear of the player and tab bar floating at the bottom.
  swipe_up
  echo "    before tapping Type a path:"
  dump_ui && nodes | sed 's/^/      /'
  tap_scrolling tap_attr resource-id folder-type || return 1
  sleep 2
  echo "    after tapping Type a path:"
  diag_windows
  wait_screen "Add a folder" 3 || echo "    (the dialog isn't in the dump; typing anyway)"
  adb shell input text "$1"
  sleep 1
  adb shell input keyevent 66
  sleep 2
  see_scrolling "$1"
}
# Scroll until a text is on screen.
see_scrolling() { for _ in 1 2 3 4; do screen_text | grep -q -x "$1" && return 0; swipe_up; done; return 1; }
add_server() { # name, protocol, port, folder
  step "open Settings" go_tab "Settings" || return 1
  step "open Servers" tap_scrolling tap_text "Servers" || return 1
  sleep 2
  step "tap Add server" tap_text "Add server" || return 1
  sleep 2
  step "type the name" type_into server-name "$1" || return 1
  if [ "$2" != "SFTP" ]; then step "choose $2" tap_text "$2" || return 1; fi
  step "type the host" type_into server-host "10.0.2.2" || return 1
  step "type the port" type_into server-port "$3" || return 1
  step "type the username" type_into server-user "kultr" || return 1
  step "type the password" type_into server-password "kultr-pass" || return 1
  step "add the folder $4" add_folder "$4" || return 1
  step "tap Test connection" tap_scrolling tap_attr resource-id server-test || return 1
  for _ in $(seq 1 30); do log_has "Server test: .*10.0.2.2:$3|Server test: (CERT|KEY)" && break; sleep 2; done
  grep "Server test:" "$OUT/logcat.txt" | tail -3
  screenshot "server-$1"
  step "sign in" log_has "Server test: signed in to $2 10.0.2.2:$3" || return 1
  echo "    after the test:"
  diag_windows
  step "close the result" eval 'tap_text "OK" || { dialog_open && adb shell input keyevent 4; }' || return 1
  sleep 1
  step "tap Save" tap_attr resource-id server-save
}

if [ -n "$played_from" ]; then
  no_soft_keyboard
  echo "== SFTP server"
  if add_server CI-SFTP SFTP 2222 music; then
    sleep 2
    go_tab "Downloads"
    sleep 1
    if tap_scrolling tap_attr content-desc "Send to server" && sleep 2 && tap_text "Send"; then
      for _ in $(seq 1 40); do log_has "Sent .* to SFTP 10.0.2.2" && break; log_has "Download of .* failed" && break; sleep 2; done
      screenshot sftp-sent
      if log_has "Sent .* to SFTP 10.0.2.2"; then echo "Sent to SFTP"; else failures+=("sending to SFTP did not finish"); screen_text | head -40; fi
      docker exec sftp ls -lR /home/kultr/music || true
      docker exec sftp sh -c 'ls /home/kultr/music | grep -q .' || failures+=("no file on the SFTP server")
    else
      failures+=("couldn't send a download to the SFTP server"); screen_text | head -40
    fi
  else
    failures+=("couldn't add the SFTP server"); screenshot sftp-add-failed; screen_text | head -40
  fi

  echo "== FTP server"
  if add_server CI-FTP FTP 2121 music; then
    sleep 2
    go_tab "Settings"
    if tap_scrolling tap_text "Save to" && sleep 2 && tap_text "CI-FTP" && tap_text "Save"; then
      if open_link "${LINKS[1]}" && sleep 2 && { tap_text "Download" || { sleep 2; tap_text "Download"; }; }; then
        for _ in $(seq 1 90); do log_has "Sent .* to FTP 10.0.2.2" && break; log_has "Download of .* failed" && break; sleep 3; done
        screenshot ftp-sent
        if log_has "Sent .* to FTP 10.0.2.2"; then echo "Downloaded to FTP"; else failures+=("the download to FTP did not finish"); screen_text | head -40; fi
        ls -lR /tmp/ftp || true
        find /tmp/ftp -name '*.mp3' | grep -q . || failures+=("no file on the FTP server")
      else
        failures+=("couldn't start a download to FTP"); screen_text | head -40
      fi
    else
      failures+=("couldn't choose the FTP server for downloads"); screen_text | head -40
    fi
  else
    failures+=("couldn't add the FTP server"); screenshot ftp-add-failed; screen_text | head -40
  fi

  echo "== Navidrome and recommendations"
  ready() { grep -c "Recommendations ready" "$OUT/logcat.txt"; }
  wait_ready() { for _ in $(seq 1 90); do [ "$(ready)" -gt "$1" ] && return 0; sleep 2; done; return 1; }
  r0=$(ready)
  if step "open Settings" go_tab "Settings" &&
    step "open Recommendations" tap_scrolling tap_text "Recommendations" &&
    step "open Navidrome" tap_scrolling tap_text "Navidrome" &&
    step "type the address" type_into navidrome-url "10.0.2.2:4533" &&
    step "type the username" type_into navidrome-user "admin" &&
    step "type the password" type_into navidrome-password "kultr-pass" &&
    step "tap Save" tap_scrolling tap_attr resource-id navidrome-save; then
    for _ in $(seq 1 40); do log_has "Navidrome: synced|Navidrome sync failed|Navidrome: .*Couldn" && break; sleep 2; done
    grep -E "Navidrome" "$OUT/logcat.txt" | grep KultrDL | tail -3
    if log_has "Navidrome: synced [1-9]"; then echo "Navidrome synced"; else failures+=("Navidrome didn't sync"); screenshot navidrome-failed; screen_text | head -40; fi
    # The plays on this server belong to "listener"; signed in as the admin, the page says to use the account you listen with.
    if wait_screen "is an admin account" 5; then echo "The page points out the admin account"; else failures+=("no hint about signing in as an admin"); fi
    wait_ready "$r0" || true
    r0=$(ready)
    if step "type the listening username" retype_into navidrome-user "listener" &&
      step "type its password" retype_into navidrome-password "listen-pass" &&
      step "tap Save" tap_scrolling tap_attr resource-id navidrome-save; then
      for _ in $(seq 1 40); do log_has "played by listener|Navidrome sync failed" && break; sleep 2; done
      grep -E "Navidrome" "$OUT/logcat.txt" | grep KultrDL | tail -2
      if log_has "Navidrome: synced [1-9][0-9]* songs \([1-9][0-9]* played by listener\)"; then
        echo "Navidrome reads the listening account's plays"
      else
        failures+=("Navidrome didn't read the listening account's plays")
      fi
      if see_attr_scrolling navidrome-admin-kept; then
        echo "Kept for rescans: $(screen_text | grep "Rescans sign in as")"
      else
        failures+=("the admin login wasn't kept for rescans"); screen_text | head -40
      fi
    else
      failures+=("couldn't switch to the listening account")
    fi
    # The recommendations rebuild after the sync, from Navidrome's plays and the songs played here.
    wait_ready "$r0"
    grep -E "KultrDL.*Recommendations" "$OUT/logcat.txt" | tail -12
    if [ "$(ready)" -gt "$r0" ]; then
      echo "Recommendations built"
      go_tab "Home"
      sleep 3
      screenshot for-you
      if screen_text | grep -q -E "^For you$"; then
        screen_text | grep -E "New releases|Made for you|Albums for you|Missing from your collection|Rediscover|Updated" | head -8
      else
        failures+=("no For you section on Home")
      fi
      grep -q -E "Recommendations ready: ([1-9][0-9]* new releases|[0-9]+ new releases, [1-9])" "$OUT/logcat.txt" || warnings+=("the recommendations came out empty")
    else
      failures+=("the recommendations didn't rebuild")
    fi
  else
    failures+=("couldn't connect Navidrome")
  fi

  echo "== Karousel"
  # The test song has played out. The shuffle button's third state, Karousel, carries on with music like it;
  # the catalogue doesn't know the test song, so it falls back on the user's own music: the Navidrome songs.
  if step "open the player" eval 'go_tab "Home" && tap_attr resource-id mini-player' &&
    step "turn shuffle on" tap_scrolling tap_attr resource-id shuffle-mode &&
    sleep 2 &&
    step "turn Karousel on" tap_attr resource-id shuffle-mode; then
    sleep 2
    if dump_ui && grep -q 'content-desc="Karousel on"' "$OUT/ui.xml"; then echo "The shuffle button shows Karousel"; else failures+=("the shuffle button doesn't show Karousel"); fi
    for _ in $(seq 1 45); do log_has "Karousel: queued|Karousel: found nothing" && break; sleep 2; done
    grep -E "KultrDL.*Karousel" "$OUT/logcat.txt" | tail -4
    if log_has "Karousel: queued [1-9]"; then
      for _ in $(seq 1 30); do log_has "Playing navidrome:" && break; sleep 2; done
      if log_has "Playing navidrome:"; then echo "Karousel carried on with a Navidrome song"; else failures+=("Karousel's songs didn't play"); fi
      # The next song is got ready while this one plays, and follows on without a pause (the songs are 35 seconds long).
      for _ in $(seq 1 20); do log_has "Ready ahead: navidrome:" && break; sleep 2; done
      if log_has "Ready ahead: navidrome:"; then echo "The next song was ready ahead"; else failures+=("the next song wasn't got ready ahead"); fi
      for _ in $(seq 1 35); do log_has "Moved on to navidrome:" && break; sleep 2; done
      grep -E "KultrDL.*(Ready ahead|Moved on to)" "$OUT/logcat.txt" | tail -4
      if log_has "Moved on to navidrome:.* without a pause"; then
        echo "The next song followed without a pause"
      elif log_has "Moved on to navidrome:"; then
        warnings+=("the next song needed loading: $(grep -o "Moved on to navidrome:.*" "$OUT/logcat.txt" | head -1)")
      else
        failures+=("the next song didn't follow on")
      fi
      screenshot karousel
      if see_scrolling "Karousel"; then echo "The queue shows Karousel's songs"; else warnings+=("no Karousel heading in the queue"); fi
    else
      failures+=("Karousel didn't add anything")
    fi
  else
    failures+=("couldn't turn Karousel on")
  fi

  echo "== Following an artist"
  # Found in search, followed there, asked about, then a release of theirs downloaded with its button.
  # (Last of all: the songs it queues are cleared with the app's data below.)
  if step "open the search" go_tab "Search" &&
    step "clear the last search" eval 'sleep 1; tap_attr content-desc "Clear" || true' &&
    step "type an artist" eval 'sleep 1; adb shell input text "Daft%sPunk"; sleep 1; wait_screen "^Artists$" 20' &&
    step "tap Follow" tap_text "Follow"; then
    for _ in $(seq 1 30); do log_has "Following: asked about" && break; sleep 2; done
    grep -E "KultrDL.*Following" "$OUT/logcat.txt" | tail -4
    if log_has "Following: asked about 1 of 1 artists"; then echo "Asked about the artist's releases"; else failures+=("following an artist didn't ask about their releases"); fi
    screenshot search-artist
    if step "open the artist" eval 'dump_ui && tap_label "Daft Punk"' && sleep 3; then
      # Scroll to the first release with a button.
      for _ in 1 2 3 4 5; do dump_ui && grep -q 'content-desc="Download [^"]*"' "$OUT/ui.xml" && break; sleep 2; swipe_up; done
      screenshot artist
      release=$(grep -o 'content-desc="Download [^"]*"' "$OUT/ui.xml" | head -1 | sed 's/^content-desc="//; s/"$//')
      if step "tap “${release:-Download …}”" eval '[ -n "$release" ] && tap_scrolling tap_attr content-desc "$release"'; then
        for _ in $(seq 1 30); do log_has "Following: [0-9]+ songs of" && break; sleep 1; done
        grep -o "Following: [0-9]* songs of.*" "$OUT/logcat.txt" | tail -1
        log_has "Following: [1-9][0-9]* songs of" || failures+=("the release's songs weren't found")
        sleep 2
        dump_ui
        grep -o 'content-desc="Downloading [^"]*percent"' "$OUT/ui.xml" | head -2
        grep -q 'content-desc="Downloading [^"]*percent"' "$OUT/ui.xml" || warnings+=("the release's button shows no progress")
        screenshot artist-downloading
      else
        failures+=("no release to download on the artist's page")
      fi
    else
      failures+=("the artist's page didn't open")
    fi
    go_tab "Library"
    if step "open Following" tap_text "Following" && step "see the artist there" wait_screen "^Daft Punk$" 10; then
      echo "The library lists the artist"
      screenshot following
    else
      failures+=("the library doesn't list the artist followed")
    fi
  else
    failures+=("couldn't follow an artist from the search")
  fi
fi
screenshot 9-end

echo "== What's new after an update"
# Cleared and installed again over itself, the app looks updated from a version that didn't keep
# track yet (1.5.0 and older): What's new must show once, and not again on the next start.
adb shell pm clear "$PKG" >/dev/null
adb install -r "$APK" >/dev/null
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell am start -W -n "$PKG/.MainActivity" >/dev/null
if wait_screen "What.s new in KultrDL" 30; then
  screenshot whats-new
  echo "Shown after the update"
  tap_text "Continue" || failures+=("What's new has no Continue button")
  sleep 2
  adb shell am force-stop "$PKG"
  adb shell am start -W -n "$PKG/.MainActivity" >/dev/null
  if ! wait_screen "Got a link|Paste link|Find something to play|Jump back in" 30; then warnings+=("Home didn't show after What's new"); fi
  if screen_text | grep -q "What.s new in KultrDL"; then failures+=("What's new came back on the next start"); else echo "Not shown again"; fi
  screenshot after-whats-new
else
  failures+=("What's new didn't show after an update")
fi

if crashed; then failures+=("the app crashed"); fi
if log_has "confirm you.re not a bot|Sign in to confirm"; then
  warnings+=("YouTube asked this CI machine to sign in")
fi

echo "== App log"
app_log | head -200
if crashed; then echo "== Crash"; grep -A40 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -80; fi

for w in "${warnings[@]}"; do echo "::warning::$w"; done
if [ ${#failures[@]} -gt 0 ]; then
  for f in "${failures[@]}"; do echo "::error::$f"; done
  exit 1
fi
echo "Smoke test passed"
