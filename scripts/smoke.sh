#!/usr/bin/env bash
# 에뮬레이터에서 앱을 실제로 조작하며 화면을 캡처하는 점검 스크립트.
# 결과: smoke/*.png, smoke/steps.txt, smoke/crash.txt
set -u
PKG=com.drawpractice.app
OUT=smoke
mkdir -p "$OUT"
LOG="$OUT/steps.txt"
: > "$LOG"

step() { echo "== $*" | tee -a "$LOG"; }
shot() { sleep 1; adb exec-out screencap -p > "$OUT/$1.png"; echo "   shot $1" >> "$LOG"; }

# 화면에서 글자(또는 설명)로 버튼을 찾아 누른다
# 에뮬레이터 자체의 "응답 없음" 창이 뜨면 '기다리기'를 눌러 닫음
dismiss_anr() {
  if grep -q "isn't responding" "$OUT/ui.xml" 2>/dev/null; then
    python3 - "$OUT/ui.xml" <<'PY' | while read -r x y; do adb shell input tap "$x" "$y"; done
import sys, re, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).getroot().iter("node"):
    if n.get("text") == "Wait":
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); print((x1+x2)//2, (y1+y2)//2); break
PY
    echo "   (시스템 응답 없음 창 닫음)" >> "$LOG"; sleep 2; return 0
  fi
  return 1
}

tap_text() {
  _tap_once "$1" && return 0
  dismiss_anr && _tap_once "$1" && return 0
  echo "   !! 못 찾음: $1" | tee -a "$LOG"
  cp "$OUT/ui.xml" "$OUT/notfound_$(date +%s%N).xml" 2>/dev/null
  return 1
}

_tap_once() {
  rm -f "$OUT/ui.xml"
  local dumpmsg; dumpmsg=$(adb shell uiautomator dump /sdcard/ui.xml 2>&1)
  adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1
  python3 - "$1" "$OUT/ui.xml" <<'PY' > "$OUT/tap.txt"
import sys, re, xml.etree.ElementTree as ET
want, path = sys.argv[1], sys.argv[2]
try:
    root = ET.parse(path).getroot()
except Exception as e:
    print("ERR"); sys.exit()
bottom = want.startswith("@bottom:")
if bottom: want = want[8:]
def match(v):
    if v is None: return False
    return v.startswith(want[:-1]) if want.endswith("*") else v == want
for n in root.iter("node"):
    if match(n.get("text")) or match(n.get("content-desc")):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        print((x1 + x2) // 2, (y2 - 25) if bottom else (y1 + y2) // 2); break
else:
    print("NOTFOUND")
PY
  local r; r=$(cat "$OUT/tap.txt")
  if [[ "$r" == "NOTFOUND" || "$r" == "ERR" ]]; then
    return 1
  fi
  adb shell input tap $r
  echo "   tap '$1' at $r" >> "$LOG"
  sleep 1
}

# S펜으로 곡선 그리기: (cx,cy) 중심 반지름 r 원
pen_circle() {
  local cx=$1 cy=$2 r=$3
  local pts; pts=$(python3 -c "
import math
for i in range(0, 37):
    a = i / 36 * 2 * math.pi
    print(int($cx + $r * math.cos(a)), int($cy + $r * math.sin(a)))")
  local first=1
  while read -r x y; do
    if [[ $first == 1 ]]; then adb shell input stylus motionevent DOWN "$x" "$y"; first=0
    else adb shell input stylus motionevent MOVE "$x" "$y"; fi
    last="$x $y"
  done <<< "$pts"
  adb shell input stylus motionevent UP $last
}


# 화면에서 글자/설명으로 찾은 요소의 범위 "x1 y1 x2 y2"
find_bounds() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1
  python3 - "$1" "$OUT/ui.xml" <<'PY'
import sys, re, xml.etree.ElementTree as ET
want, path = sys.argv[1], sys.argv[2]
try: root = ET.parse(path).getroot()
except Exception: print("NOTFOUND"); sys.exit()
for n in root.iter("node"):
    v = n.get("content-desc") or n.get("text") or ""
    if (v.startswith(want[:-1]) if want.endswith("*") else v == want):
        print(" ".join(re.findall(r"\d+", n.get("bounds")))); break
else: print("NOTFOUND")
PY
}

long_text() {
  local b; b=$(find_bounds "$1")
  if [[ "$b" == "NOTFOUND" ]]; then echo "   !! 못 찾음(길게): $1" | tee -a "$LOG"; return 1; fi
  set -- $b; local x=$(( ($1 + $3) / 2 )) y=$(( ($2 + $4) / 2 ))
  adb shell input swipe $x $y $x $y 900; sleep 1
}

# 바퀴 판(칸 사이 빈 곳)을 잡고 (ex, ey)로 끌기
drag_wheel() {
  local b; b=$(find_bounds "도구 바퀴*")
  if [[ "$b" == "NOTFOUND" ]]; then echo "   !! 바퀴 없음" | tee -a "$LOG"; return 1; fi
  set -- $b $1 $2
  local sxy; sxy=$(python3 -c "
import math
x1,y1,x2,y2=$1,$2,$3,$4; cx=(x1+x2)/2; cy=(y1+y2)/2; r=(x2-x1)/2*0.88
a=math.radians(-67.5); print(int(cx+r*math.cos(a)), int(cy+r*math.sin(a)))")
  adb shell input swipe $sxy $5 $6 900; sleep 1
}


# 긴 메뉴 아래쪽 항목: 못 찾으면 메뉴를 위로 밀어 올린 뒤 다시
tap_menu() {
  _tap_once "$1" && return 0
  read W H <<< "$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr 'x' ' ')"
  adb shell input swipe $((W - 280)) $((H - 400)) $((W - 280)) 500 400; sleep 1
  tap_text "$1"
}

adb logcat -c
# 전체 화면 첫 안내(Viewing full screen)가 버튼을 가리지 않도록
adb shell settings put secure immersive_mode_confirmations confirmed
step "설치"
adb install -r app/build/outputs/apk/debug/app-debug.apk | tee -a "$LOG"
adb shell wm size | tee -a "$LOG"
# 에뮬레이터 런처가 느려서 '응답 없음' 창을 자주 띄우므로 꺼 둠 (앱 점검과 무관)
adb shell pm disable-user --user 0 com.google.android.apps.nexuslauncher 2>&1 | tee -a "$LOG"
sleep 10
# 테스트가 남긴 그림(타일 경계 확인용) 가져오기
adb pull "/sdcard/Pictures/끄적" "$OUT/test_pictures" >/dev/null 2>&1 || true

step "1. 앱 실행 → 갤러리"
adb shell am start -W -n $PKG/.MainActivity | tee -a "$LOG"
sleep 3; shot 01_gallery_empty

step "2. 새 그림 만들기"
tap_text "새 그림"; shot 02_new_dialog
tap_text "만들기"; sleep 4
tap_text "Got it" || true
shot 03_editor_empty

read W H < <(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr 'x' ' ')
CX=$((W / 2)); CY=$((H / 2))
echo "   screen ${W}x${H}" >> "$LOG"

step "3. S펜으로 그리기 (삼각형 + 선)"
R=$((H / 6))
adb shell input stylus swipe $CX $((CY - R)) $((CX + R)) $((CY + R)) 500
adb shell input stylus swipe $((CX + R)) $((CY + R)) $((CX - R)) $((CY + R)) 500
adb shell input stylus swipe $((CX - R)) $((CY + R)) $CX $((CY - R)) 500
adb shell input stylus swipe $((CX - H / 6)) $((CY + H / 4)) $((CX + H / 6)) $((CY + H / 4)) 500
adb shell input stylus swipe $CX $((CY + H / 6)) $CX $((CY + H / 3)) 500
shot 04_drawn

step "4. 손가락 한 개로는 그려지지 않고 화면만 이동해야 함"
adb shell input touchscreen swipe $((CX + 200)) $((CY)) $((CX + 350)) $((CY + 60)) 400
shot 05_after_finger_pan
tap_text "더 보기"; shot 06a_more_menu
tap_text "화면 맞춤"; shot 06_fit

step "5. 레이어 창"
tap_text "레이어"; shot 07_layers
tap_text "레이어 추가"; shot 08_layer_added
tap_text "합성 모드" && shot 09_blend_dialog && adb shell input keyevent BACK
tap_text "레이어"

step "6. 색 선택 창"
tap_text "색"; shot 10_color_ring
tap_text "완료"

step "7. 브러시 설정 (선택된 브러시를 한 번 더)"
tap_text "브러시"; shot 11_brush_settings
tap_text "닫기"

step "8. 채우기 도구로 원 안 채우기"
tap_text "도구"; shot 11a_tool_grid; tap_text "채우기"
adb shell input stylus tap $CX $((CY + R / 2))
shot 12_filled

step "9. 실행 취소 / 다시 실행 버튼"
tap_text "되돌리기"; shot 13_undo
tap_text "다시 하기"; shot 14_redo

step "10. 대칭 자 / 도형 / 올가미"
tap_text "도구"; tap_text "대칭 자"; shot 15_symmetry_dialog
tap_text "좌우 대칭"; tap_text "닫기"
tap_text "브러시"
adb shell input stylus swipe $((CX - H / 3)) $((CY - H / 3)) $((CX - H / 4)) $((CY - H / 5)) 400
shot 16_symmetry_drawn
tap_text "도구"; tap_text "대칭 자"; tap_text "없음"; tap_text "닫기"
tap_text "도구"; tap_text "도형"
adb shell input stylus swipe $((CX + H / 3)) $((CY - H / 3)) $((CX + H / 2)) $((CY - H / 5)) 400
tap_text "도구"; tap_text "올가미 칠"
adb shell input stylus swipe $((CX - H / 2)) $((CY + H / 3)) $((CX - H / 3)) $((CY + H / 3)) 300
shot 17_shape_lasso

step "11. 참고·타이머 창"
tap_text "도구"; tap_text "참고·타이머"; shot 18_reference
tap_text "1분" && shot 19_interval && adb shell input keyevent BACK
tap_text "✕"

step "12. 좌우 반전 보기"
tap_text "좌우 반전"; shot 20_flipped
tap_text "좌우 반전"

step "13. 메뉴 / 사용법"
tap_text "더 보기"; shot 21_menu
tap_menu "제스처·단축키 안내"; shot 22_help
tap_text "확인"

step "14. 내보내기"
tap_text "더 보기"; tap_text "내보내기"; tap_text "PNG로 갤러리에 저장 (배경 포함)"; sleep 3; shot 23_exported
adb shell ls "/sdcard/Pictures/끄적/" | tee -a "$LOG"

step "14-1. 필터: 톤 커브 (미리보기 후 적용)"
tap_text "도구"; tap_text "필터"; shot 30_filter_menu
tap_text "톤 커브"; sleep 2; shot 31_curves
tap_text "적용"; sleep 2

step "14-2. 필터: 그라데이션 맵 → 조정 레이어로"
tap_text "도구"; tap_text "필터"; tap_text "그라데이션 맵"; sleep 1
tap_text "노을"; sleep 2; shot 32_gradient_map
tap_text "조정 레이어로"; sleep 2
tap_text "레이어"; shot 33_adjust_layer_panel

step "14-3. 벡터 레이어 + 벡터 편집"
tap_text "레이어 더 보기"; tap_text "+ 벡터 레이어"; tap_text "레이어"
tap_text "브러시"
adb shell input stylus swipe $((CX - H / 3)) $((CY - H / 3)) $((CX + H / 3)) $((CY - H / 3)) 500
tap_text "도구"; tap_text "벡터 편집"
adb shell input stylus tap $CX $((CY - H / 3)); sleep 1; shot 34_vector_selected
adb shell input stylus swipe $CX $((CY - H / 3)) $CX $((CY - H / 4)) 400; sleep 1; shot 35_vector_moved
tap_text "브러시"

step "14-4. 애니메이션 모드"
tap_text "더 보기"; tap_menu "애니메이션 모드 켜기 (레이어 = 프레임)"; sleep 2; shot 36_anim_mode
tap_text "+ 프레임"; sleep 1
adb shell input stylus swipe $((CX - 100)) $((CY + 50)) $((CX + 100)) $((CY + 80)) 300
sleep 1; shot 37_anim_frame2_onion
tap_text "▶ 재생"; sleep 2; shot 38_anim_playing
tap_text "⏸ 멈춤"
tap_text "⚙ 설정"; shot 39_anim_settings; tap_text "닫기"
tap_text "더 보기"; tap_menu "애니메이션 모드 끄기"; sleep 1

step "14-5. 키보드 단축키 설정"
tap_text "더 보기"; tap_menu "키보드 단축키 설정"; sleep 1; shot 40_shortcuts
tap_text "닫기"

step "14-6. 브러시 고르기 창 + 편집기"
tap_text "브러시"; sleep 1; tap_text "브러시" || true; sleep 2; shot 41_brush_picker
tap_text "페인트"; sleep 1; shot 42_brush_paint
tap_text "효과·스탬프"; sleep 1; shot 43_brush_fx
tap_text "평붓" || true
tap_text "효과·스탬프" || true; tap_text "반짝이"; sleep 1
adb shell input stylus swipe $((CX - H / 3)) $((CY + H / 3)) $((CX + H / 3)) $((CY + H / 3)) 600
shot 44_sparkle_drawn
tap_text "브러시"; tap_text "지금 브러시 편집"; sleep 2; shot 45_brush_editor
tap_text "취소"

step "14-7. 선택 → 변형"
tap_text "선택"
adb shell input stylus swipe $((CX - H / 4)) $((CY - H / 4)) $((CX + H / 4)) $((CY + H / 4)) 400
sleep 1; shot 46_selection
tap_text "변형"; sleep 2; shot 47_transform
adb shell input stylus swipe $CX $CY $((CX + H / 4)) $((CY - H / 8)) 500
sleep 1; shot 48_transform_moved
tap_text "✓ 적용"; sleep 1
tap_text "해제"

step "14-8. 텍스트"
tap_text "도구"; tap_text "텍스트"
adb shell input stylus tap $((CX - H / 3)) $((CY - H / 3)); sleep 2; shot 49_text_dialog
adb shell input text "Hello"; sleep 1
tap_text "확인"; sleep 2; shot 50_text_added

step "14-9. 레이어 폴더"
tap_text "레이어"; tap_text "새 폴더"; sleep 1; shot 51_folder

step "14-10. 필압 설정과 숫자 입력"
tap_text "레이어"
tap_text "더 보기"; tap_text "필압 설정*"; sleep 1; shot 52_pressure_dialog
tap_text "강하게 80"; sleep 1; shot 53_pressure_strong; tap_text "적용"
tap_text "@bottom:크기*"; sleep 1; shot 54_size_input
tap_text "12px"; sleep 1; tap_text "적용"; sleep 1; shot 55_size_applied
tap_text "레이어"
tap_text "브러시"

step "14-11. 빠른 도형 · 도형 편집 · 안내선"
tap_text "레이어 4"; sleep 1; tap_text "레이어"; sleep 1
adb shell "input stylus motionevent DOWN $((CX - 150)) $((CY + 120)); input stylus motionevent MOVE $((CX - 40)) $((CY + 112)); input stylus motionevent MOVE $((CX + 150)) $((CY + 128)); sleep 1.5; input stylus motionevent UP $((CX + 150)) $((CY + 128))"
sleep 1; shot 56_quickshape_edit
tap_text "반듯하게"; sleep 1; shot 57_quickshape_perfect
tap_text "종류 바꾸기"; sleep 1; shot 58_shape_kinds
tap_text "원"; sleep 1; shot 59_shape_circle
tap_text "✓ 완료"; sleep 1
tap_text "도구"; tap_text "안내선·투시"; sleep 1; shot 60_guide_dialog
tap_text "2점 투시"; tap_text "소실점 옮기기"; sleep 1; shot 61_guide_edit
tap_text "✓ 완료"; sleep 1
tap_text "도구"; tap_text "안내선·투시"; tap_text "끄기"; tap_text "닫기"
tap_text "더 보기"; tap_text "도구 숨기기*"; sleep 1; shot 62_ui_hidden
tap_text "도구 보이기"; sleep 1; shot 63_ui_shown

step "14-12. 엄지 바퀴: 옮기기 · 칸 바꾸기 · 색 고리 · 막대"
sleep 1; shot 64_wheel
read W H <<< "$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr 'x' ' ')"
drag_wheel 420 $((H - 420)); sleep 1; shot 65_wheel_left
drag_wheel $((W - 420)) $((H - 420)); sleep 1
long_text "채우기"; sleep 1; shot 66_slot_menu
tap_text "도형"; sleep 1; shot 67_slot_changed
long_text "도형"; tap_text "채우기"
tap_text "색"; sleep 1; shot 68_color_ring
tap_text "완료"
tap_text "더 보기"; tap_text "도구 배치: 아래 막대로 바꾸기"; sleep 1; shot 69_bar_mode
tap_text "더 보기"; tap_text "도구 배치: 엄지 바퀴로 바꾸기"; sleep 1

step "15. 갤러리로 돌아가기 (자동 저장)"
tap_text "갤러리로"; sleep 4; shot 24_gallery_saved

step "16. 다시 열어서 그림이 남아 있는지"
tap_text "D01"
sleep 4; shot 25_reopened
adb shell input keyevent BACK; sleep 3

step "17. 회전 (가로↔세로)"
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 3; shot 26_rotated_gallery
adb shell settings put system user_rotation 0; sleep 2

step "크래시 확인"
adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime|Process: $PKG" -A 25 > "$OUT/crash.txt" || true
adb logcat -d | grep -iE "drawpractice|DrawActivity|CanvasView" | tail -200 > "$OUT/app_log.txt" || true
if grep -q "Process: $PKG" "$OUT/crash.txt"; then echo "!! 크래시 발생" | tee -a "$LOG"; else echo "크래시 없음" | tee -a "$LOG"; fi
