#!/usr/bin/env bash
# Starts a fake camera farm on rtsp://127.0.0.1:8554 (user "admin", password "p@ss:W0rd#1"):
#
#   Reolink-style  /Preview_01_main (1080p H.264)   /Preview_01_sub (360p H.264)
#                  /Preview_02_main (1080p H.265)   /Preview_02_sub (360p H.264)
#   Dahua-style    /cam/realmonitor?channel=1&subtype=0|1   (720p H.264, query ignored)
#
# From the Android emulator the host is 10.0.2.2. Requires ffmpeg and mediamtx
# (https://github.com/bluenviron/mediamtx/releases). Usage: start.sh [path/to/mediamtx]
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
mediamtx="${1:-mediamtx}"
font="/System/Library/Fonts/Supplemental/Arial.ttf"
publish="rtsp://publisher:publisher@127.0.0.1:8554"
pids=()

cleanup() { kill "${pids[@]}" 2>/dev/null || true; }
trap cleanup EXIT INT TERM

"$mediamtx" "$here/mediamtx.yml" &
pids+=($!)
sleep 1

# publish <path> <size> <pattern> <label> <encoder args...>
publish() {
  local path="$1" size="$2" pattern="$3" label="$4"
  shift 4
  while true; do
    ffmpeg -hide_banner -loglevel error -re \
      -f lavfi -i "${pattern}=size=${size}:rate=15" \
      -vf "drawtext=fontfile=${font}:text='${label} %{localtime\:%H\\\\\:%M\\\\\:%S}':x=20:y=20:fontsize=h/12:fontcolor=white:box=1:boxcolor=black@0.6" \
      -pix_fmt yuv420p -g 30 "$@" -f rtsp -rtsp_transport tcp "${publish}/${path}" || true
    sleep 1
  done
}

publish Preview_01_main 1920x1080 testsrc2 "REOLINK CH1 MAIN" -c:v h264_videotoolbox -realtime 1 -b:v 4M &
pids+=($!)
publish Preview_01_sub 640x360 testsrc2 "REOLINK CH1 SUB" -c:v libx264 -preset ultrafast -tune zerolatency -b:v 512k &
pids+=($!)
publish Preview_02_main 1920x1080 smptehdbars "REOLINK CH2 MAIN H265" -c:v hevc_videotoolbox -realtime 1 -b:v 3M -tag:v hvc1 &
pids+=($!)
publish Preview_02_sub 640x360 smptehdbars "REOLINK CH2 SUB" -c:v libx264 -preset ultrafast -tune zerolatency -b:v 512k &
pids+=($!)
publish cam/realmonitor 1280x720 mandelbrot "DAHUA CH1" -c:v libx264 -preset ultrafast -tune zerolatency -b:v 1500k &
pids+=($!)

echo "Fake cameras running. Press Ctrl+C to stop."
wait
