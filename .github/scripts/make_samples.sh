#!/usr/bin/env bash
# Makes one short sample per container / codec / subtitle type for the format test.
# Usage: make_samples.sh <out-dir>
set -u
D="$1"; mkdir -p "$D"
V="-f lavfi -i testsrc2=duration=20:size=320x240:rate=25"
A="-f lavfi -i sine=frequency=440:duration=20"
mk() { # name args...
  local n="$1"; shift
  if ffmpeg -y -loglevel error "$@" "$D/$n" 2>"$D/$n.err"; then echo "made $n"; rm -f "$D/$n.err"; else echo "SKIP $n: $(tail -1 "$D/$n.err")"; rm -f "$D/$n"; fi
}
printf '1\n00:00:00,500 --> 00:00:19,000\nVillan subtitle test\n' > "$D/sub.srt"
printf '[Script Info]\nScriptType: v4.00+\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, BackColour, Bold, Italic, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\nStyle: Default,Arial,28,&H00FFFFFF,&H00000000,0,0,1,2,0,2,10,10,10,1\n\n[Events]\nFormat: Layer, Start, End, Style, Text\nDialogue: 0,0:00:00.50,0:00:19.00,Default,Villan ASS test\n' > "$D/sub.ass"

mk h264_aac.mp4      $V $A -c:v libx264 -pix_fmt yuv420p -c:a aac -shortest
mk hevc_ac3_srt.mkv  $V $A -i "$D/sub.srt" -map 0:v -map 1:a -map 2:s -c:v libx265 -pix_fmt yuv420p -c:a ac3 -c:s srt -shortest
mk h264_eac3_ass.mkv $V $A -i "$D/sub.ass" -map 0:v -map 1:a -map 2:s -c:v libx264 -pix_fmt yuv420p -c:a eac3 -c:s ass -shortest
mk h264_dts.mkv      $V $A -c:v libx264 -pix_fmt yuv420p -c:a dca -strict -2 -shortest
mk h264_truehd.mkv   $V $A -c:v libx264 -pix_fmt yuv420p -c:a truehd -strict -2 -shortest
mk h264_flac.mkv     $V $A -c:v libx264 -pix_fmt yuv420p -c:a flac -shortest
mk vp9_opus.webm     $V $A -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -b:v 300k -c:a libopus -shortest
mk vp8_vorbis.webm   $V $A -c:v libvpx -deadline realtime -cpu-used 8 -b:v 300k -c:a libvorbis -shortest
mk av1_opus.mkv      $V $A -c:v libaom-av1 -cpu-used 8 -row-mt 1 -b:v 200k -c:a libopus -shortest
mk mpeg4_mp3.avi     $V $A -c:v mpeg4 -q:v 5 -c:a libmp3lame -shortest
mk wmv2_wma.wmv      $V $A -c:v wmv2 -q:v 5 -c:a wmav2 -shortest
mk flv1_mp3.flv      $V $A -c:v flv1 -q:v 5 -c:a libmp3lame -ar 44100 -shortest
mk mpeg2_mp2.mpg     $V $A -c:v mpeg2video -q:v 5 -c:a mp2 -shortest
mk h264_aac.ts       $V $A -c:v libx264 -pix_fmt yuv420p -c:a aac -shortest
mk h264_aac.m2ts     $V $A -c:v libx264 -pix_fmt yuv420p -c:a aac -mpegts_m2ts_mode 1 -f mpegts -shortest
mk theora_vorbis.ogv $V $A -c:v libtheora -q:v 6 -c:a libvorbis -shortest
mk mpeg4_aac.3gp     $V $A -c:v mpeg4 -q:v 5 -c:a aac -ar 16000 -ac 1 -shortest
mk h264_alac.mov     $V $A -c:v libx264 -pix_fmt yuv420p -c:a alac -shortest
mk h264_movtext.mp4  $V $A -i "$D/sub.srt" -map 0:v -map 1:a -map 2:s -c:v libx264 -pix_fmt yuv420p -c:a aac -c:s mov_text -shortest
mk rv20_ac3.rm      $V $A -c:v rv20 -q:v 5 -c:a ac3 -shortest
mk mpeg2_ac3.vob     $V $A -c:v mpeg2video -q:v 5 -c:a ac3 -f vob -shortest
mk mpeg4_mp3.divx    $V $A -c:v mpeg4 -q:v 5 -c:a libmp3lame -f avi -shortest
mk h264_aac.f4v      $V $A -c:v libx264 -pix_fmt yuv420p -c:a aac -f mp4 -shortest
mk mpeg2_pcm.mxf   -f lavfi -i testsrc2=duration=20:size=720x576:rate=25 $A -c:v mpeg2video -q:v 5 -c:a pcm_s16le -ar 48000 -shortest
ls -la "$D"
mkdir -p "$D/hls" && ffmpeg -y -loglevel error $V $A -c:v libx264 -pix_fmt yuv420p -c:a aac -shortest -f hls -hls_time 4 -hls_playlist_type vod "$D/hls/index.m3u8" && echo "made hls/index.m3u8"
