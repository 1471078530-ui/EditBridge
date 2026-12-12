#!/usr/bin/env bash
# 模拟 EditBridge 服务端：把一次建模拆成很多条命令，逐条下发。
# 用途：验证「看得见的过程」——零件是一条条出现的，不是一瞬间全冒出来。
#
# 用法：./test_bridge.sh [输出目录]（默认输出到脚本旁边的 out/）

set -u

TOKEN=$(cat "$HOME/.editbridge/blender_token")
BASE="http://127.0.0.1:9877"
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="${1:-$HERE/out}"
mkdir -p "$OUT"

send() {
  local body="$1"
  local gap="${2:-0.16}"
  if ! curl -s -m 200 -X POST \
      -H "X-EditBridge-Token: $TOKEN" \
      -H "Content-Type: application/json" \
      --data-binary "$body" "$BASE/exec"; then
    echo "  !! 请求失败"
  fi
  echo
  sleep "$gap"
}

echo "== 1. 清空上一轮 =="
send '{"cmd":"clear","params":{}}'

echo "== 2. 环境 =="
send '{"cmd":"world","params":{}}'
send '{"cmd":"add_part","params":{"shape":"cube","name":"shade","loc":[0,0,-0.03],"scale":[9,9,0.05],"material":"dark"}}'
send '{"cmd":"light","params":{}}'

echo "== 2.5 先架相机 =="
send '{"cmd":"camera","params":{"loc":[3.0,-3.4,2.05],"look_at":[0,0,1.02],"lens":62}}'
send '{"cmd":"view_camera","params":{}}'

echo "== 3. 身体 =="
send '{"cmd":"add_part","params":{"shape":"cube","name":"body","loc":[0,0,0.95],"scale":[0.62,0.42,0.7],"material":"teal","bevel":0.05}}'

echo "== 4. 头 =="
send '{"cmd":"add_part","params":{"shape":"sphere","name":"head","loc":[0,0,1.62],"scale":[0.68,0.63,0.61],"material":"teal"}}'

echo "== 5. 眼睛 =="
send '{"cmd":"add_part","params":{"shape":"sphere","name":"eye_l","loc":[-0.13,-0.32,1.66],"scale":[0.13,0.09,0.13],"material":"glow"}}'
send '{"cmd":"add_part","params":{"shape":"sphere","name":"eye_r","loc":[0.13,-0.32,1.66],"scale":[0.13,0.09,0.13],"material":"glow"}}'

echo "== 6. 手臂 =="
send '{"cmd":"add_part","params":{"shape":"cylinder","name":"arm_l","loc":[-0.41,0,1.06],"scale":[0.15,0.15,0.55],"rot":[0,8,0],"material":"dark"}}'
send '{"cmd":"add_part","params":{"shape":"cylinder","name":"arm_r","loc":[0.41,0,1.06],"scale":[0.15,0.15,0.55],"rot":[0,-8,0],"material":"dark"}}'

echo "== 7. 腿脚 =="
send '{"cmd":"add_part","params":{"shape":"cylinder","name":"leg_l","loc":[-0.18,0,0.36],"scale":[0.18,0.18,0.42],"material":"dark"}}'
send '{"cmd":"add_part","params":{"shape":"cylinder","name":"leg_r","loc":[0.18,0,0.36],"scale":[0.18,0.18,0.42],"material":"dark"}}'
send '{"cmd":"add_part","params":{"shape":"cube","name":"foot_l","loc":[-0.18,-0.06,0.12],"scale":[0.26,0.38,0.12],"material":"teal","bevel":0.03}}'
send '{"cmd":"add_part","params":{"shape":"cube","name":"foot_r","loc":[0.18,-0.06,0.12],"scale":[0.26,0.38,0.12],"material":"teal","bevel":0.03}}'

echo "== 8. 天线 =="
send '{"cmd":"add_part","params":{"shape":"cylinder","name":"antenna","loc":[0,0,1.98],"scale":[0.024,0.024,0.24],"material":"dark"}}'
send '{"cmd":"add_part","params":{"shape":"sphere","name":"tip","loc":[0,0,2.12],"scale":[0.09,0.09,0.09],"material":"glow"}}'


echo "== 10. 渲染并保存（会卡一会儿） =="
send "{\"cmd\":\"render\",\"params\":{\"path\":\"$OUT/bridge_robot.png\",\"resolution\":900,\"samples\":24}}" 0.3
send "{\"cmd\":\"save\",\"params\":{\"path\":\"$OUT/bridge_robot.blend\"},\"final\":true}" 0.3

echo "== 完成 =="
ls -lh "$OUT"
