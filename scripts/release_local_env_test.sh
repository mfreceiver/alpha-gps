#!/usr/bin/env bash
# rl_load_release_config / rl_cfg_py（scripts/release_lib.sh）+ release_build.sh 接线自测：
# 发布仓库固定为 GitHub（mfreceiver/alpha-gps），本机只有三个可选键，外置到不入库的
# scripts/release.local.env（或同名 ALPHAGPS_* 环境变量）：文件缺失时全部取默认值。
# 纯离线；远端名只用占位值 my-forge.1 / gh。
#   场景 1  合法文件（含注释/空行）→ GITHUB_REMOTE 默认 github / 文件值
#   场景 2  环境变量优先于文件；空串视为未设置
#   场景 3  非法键（未知键 / export 前缀 / 小写键 / 键后空白 / 已退役的主仓库键）→ fail-closed
#   场景 4  非法值字符（空格 引号 $ 反引号 ; 括号 @ 非 ASCII CR NUL 空值）→ fail-closed
#   场景 5  值形态非法（'..' / 前导 '-' / 含 '/'）→ fail-closed
#   场景 6  重复键 → fail-closed
#   场景 7  文件缺失 / 空文件 / 只含注释 → 通过并取默认值，不报错
#   场景 8  接口：只接受一个可选的配置文件路径参数（旧的第二个 need 形参已退役，多出的参数 fail-closed）
#   场景 9  非法环境变量值 → fail-closed；目录/符号链接 → fail-closed
#   场景 10 文件内容绝不被执行（命令替换/反引号被拒，marker 文件不出现）
#   场景 11 入库示例 release.local.env.example 可被解析，.gitignore 忽略真实文件
#   场景 12 release_build.sh 接线：无配置也进入签名预检；非法文件在签名预检之前终止；--help 无需配置
#   场景 13 变异验证：弱实现（值字符校验被删 / 形态校验被删 / 重复键检查被删）必须放行对应坏输入
#   场景 14 可选键 ALPHAGPS_SIGNING_KEYSTORE / ALPHAGPS_SIGNING_ALIAS（库层）：未配置保持调用方默认值；
#           配置后生效（'~/'→$HOME/、绝对路径）；env 优先于文件；非法值/形态 fail-closed；不执行；变异验证
#   场景 15 release_build.sh 接线：默认 / 配置 / env 覆盖三种情形下传给 keytool 的 -keystore / -alias；
#           非法配置在签名预检之前终止；--help 提及两键
#   场景 16 pass 唯一来源及缺失 fail-closed
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
LIB=$HERE/release_lib.sh
source "$HERE/release_test_pass_stub.sh"
# shellcheck source=release_lib.sh
source "$LIB"

TMP=$(mktemp -d)
trap 'rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0
check() { # check <desc> <expr...>
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"
  else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

# 清掉测试进程里可能存在的真实配置环境变量，保证用例只受显式输入影响
unset ALPHAGPS_GITHUB_REMOTE ALPHAGPS_SIGNING_KEYSTORE ALPHAGPS_SIGNING_ALIAS
ENVU=(-u ALPHAGPS_GITHUB_REMOTE -u ALPHAGPS_SIGNING_KEYSTORE -u ALPHAGPS_SIGNING_ALIAS)

# load <file> [VAR=val ...] → 在干净子 shell 里加载并打印三个全局；rc 透传
load() {
  local file=$1; shift
  env "${ENVU[@]}" "$@" bash -c 'source "$1"; rl_load_release_config "$2" || exit 1; printf "%s|%s|%s\n" "$GITHUB_REMOTE" "${SIGNING_KEYSTORE_PATH-}" "${SIGNING_KEY_ALIAS-}"' _ "$LIB" "$file"
}
good_file() { # $1=路径 → 只含注释与远端名（主仓库三项已退役，不再出现）
  printf '%s\n' '# 注释行' '' 'ALPHAGPS_GITHUB_REMOTE=github' > "$1"
}
rejects() { # rejects <desc> <文件内容 printf 格式> [参数...]：写文件 → load 非零且 stderr 有 FAIL
  local desc=$1 content=$2
  printf "$content" > "$TMP/case.env"
  load "$TMP/case.env" >"$TMP/out" 2>"$TMP/err"; local rc=$?
  check "拒绝: $desc" test "$rc" -ne 0
  check "拒绝: $desc → stderr 含 FAIL" grep -q "FAIL" "$TMP/err"
}

echo "== 场景 1: 合法文件 =="
good_file "$TMP/good.env"
OUT=$(load "$TMP/good.env" 2>"$TMP/err"); RC=$?
check "合法文件 rc=0 且远端名取文件值" test "$RC" -eq 0 -a "$OUT" == "github||"
printf 'ALPHAGPS_GITHUB_REMOTE=gh\n' > "$TMP/ok2.env"
OUT=$(load "$TMP/ok2.env" 2>"$TMP/err"); RC=$?
check "自定义远端名 gh" test "$RC" -eq 0 -a "$OUT" == "gh||"
printf 'ALPHAGPS_GITHUB_REMOTE=my-forge.1' > "$TMP/nonl.env"
OUT=$(load "$TMP/nonl.env" 2>"$TMP/err"); RC=$?
check "末行无换行同样可解析" test "$RC" -eq 0 -a "$OUT" == "my-forge.1||"

echo "== 场景 2: 环境变量优先于文件 =="
OUT=$(load "$TMP/good.env" ALPHAGPS_GITHUB_REMOTE=ghub 2>"$TMP/err"); RC=$?
check "env 覆盖 GITHUB_REMOTE" test "$RC" -eq 0 -a "$OUT" == "ghub||"
OUT=$(load "$TMP/good.env" ALPHAGPS_GITHUB_REMOTE= 2>/dev/null); RC=$?
check "env 为空串视为未设置 → 取文件值" test "$RC" -eq 0 -a "$OUT" == "github||"
OUT=$(load "$TMP/nonexistent.env" ALPHAGPS_GITHUB_REMOTE=ghub 2>"$TMP/err"); RC=$?
check "文件不存在时 env 同样生效" test "$RC" -eq 0 -a "$OUT" == "ghub||"

echo "== 场景 3: 非法键 → fail-closed =="
rejects "未知键 EVIL=1" 'EVIL=1\n'
rejects "export 前缀" 'export ALPHAGPS_GITHUB_REMOTE=github\n'
rejects "小写键" 'alphagps_github_remote=github\n'
rejects "键后空白 KEY =v" 'ALPHAGPS_GITHUB_REMOTE =github\n'
rejects "等号后空白 KEY= v" 'ALPHAGPS_GITHUB_REMOTE= github\n'
# 退役键的错误要点名该键（便于所有者清理本机文件）：每条都在对应用例返回后立即断言它自己的 stderr
# （夹具的 stderr 会被下一个用例覆盖，事后统一 grep 读到的是别的用例）
rejects "已退役的主仓库键 ALPHAGPS_PRIMARY_HOST（不再接受，须从本机文件删除）" 'ALPHAGPS_PRIMARY_HOST=forge.example.com:443\n'
check "退役键的错误点名该键 ALPHAGPS_PRIMARY_HOST" grep -q "ALPHAGPS_PRIMARY_HOST" "$TMP/err"
rejects "已退役的主仓库键 ALPHAGPS_PRIMARY_REPO" 'ALPHAGPS_PRIMARY_REPO=owner/alphagps\n'
check "退役键的错误点名该键 ALPHAGPS_PRIMARY_REPO" grep -q "ALPHAGPS_PRIMARY_REPO" "$TMP/err"
rejects "已退役的主仓库键 ALPHAGPS_PRIMARY_REMOTE" 'ALPHAGPS_PRIMARY_REMOTE=origin\n'
check "退役键的错误点名该键 ALPHAGPS_PRIMARY_REMOTE" grep -q "ALPHAGPS_PRIMARY_REMOTE" "$TMP/err"
rejects "无等号行" 'ALPHAGPS_GITHUB_REMOTE\n'
rejects "行首空白" ' ALPHAGPS_GITHUB_REMOTE=github\n'

echo "== 场景 4: 非法值字符 → fail-closed =="
rejects "值含空格" 'ALPHAGPS_GITHUB_REMOTE=git hub\n'
rejects "尾随空格" 'ALPHAGPS_GITHUB_REMOTE=github \n'
rejects "单引号" "ALPHAGPS_GITHUB_REMOTE='github'\\n"
rejects "双引号" 'ALPHAGPS_GITHUB_REMOTE="github"\n'
rejects "\$ 变量展开" 'ALPHAGPS_GITHUB_REMOTE=$HOME\n'
rejects "反引号" 'ALPHAGPS_GITHUB_REMOTE=`id`\n'
rejects "分号" 'ALPHAGPS_GITHUB_REMOTE=gh;\n'
rejects "圆括号" 'ALPHAGPS_GITHUB_REMOTE=(gh)\n'
rejects "@ 符号（userinfo 旁路）" 'ALPHAGPS_GITHUB_REMOTE=u@github\n'
rejects "非 ASCII" 'ALPHAGPS_GITHUB_REMOTE=远端\n'
rejects "CR 行尾" 'ALPHAGPS_GITHUB_REMOTE=github\r\n'
rejects "NUL 字节" 'ALPHAGPS_GITHUB_REMOTE=github\0\n'
rejects "空值" 'ALPHAGPS_GITHUB_REMOTE=\n'

echo "== 场景 5: 值形态非法 → fail-closed =="
rejects "远端名含 '..'" 'ALPHAGPS_GITHUB_REMOTE=git..hub\n'
rejects "远端名前导 '-'（git 选项注入）" 'ALPHAGPS_GITHUB_REMOTE=--upload-pack=x\n'
rejects "远端名含 '/'" 'ALPHAGPS_GITHUB_REMOTE=a/b\n'

echo "== 场景 6: 重复键 → fail-closed =="
rejects "同键两行" 'ALPHAGPS_GITHUB_REMOTE=github\nALPHAGPS_GITHUB_REMOTE=gh\n'
check "错误点名『重复』" grep -q "重复" "$TMP/err"

echo "== 场景 7: 文件缺失 / 空文件 / 只含注释 → 取默认值 =="
OUT=$(load "$TMP/nonexistent.env" 2>"$TMP/err"); RC=$?
check "文件不存在且无 env → 通过，远端名默认 github，无 stderr" test "$RC" -eq 0 -a "$OUT" == "github||" -a ! -s "$TMP/err"
: > "$TMP/empty.env"
OUT=$(load "$TMP/empty.env" 2>"$TMP/err"); RC=$?
check "空文件 → 通过" test "$RC" -eq 0 -a "$OUT" == "github||"
printf '# 只有注释\n\n' > "$TMP/comment.env"
OUT=$(load "$TMP/comment.env" 2>"$TMP/err"); RC=$?
check "只含注释 → 通过" test "$RC" -eq 0 -a "$OUT" == "github||"
printf 'ALPHAGPS_SIGNING_ALIAS=only-alias.1\n' > "$TMP/partial.env"
OUT=$(load "$TMP/partial.env" 2>"$TMP/err"); RC=$?
check "只给 alias → 通过，远端名仍默认" test "$RC" -eq 0 -a "$OUT" == "github||only-alias.1"

echo "== 场景 8: 接口不再接受参数 =="
good_file "$TMP/need.env"
bash -c 'source "$1"; rl_load_release_config "$2" 0' _ "$LIB" "$TMP/need.env" >"$TMP/out" 2>"$TMP/err"; RC=$?
check "旧的 need 形参（rl_load_release_config <文件> 0）→ fail-closed" test "$RC" -ne 0 -a ! -s "$TMP/out"
check "多出的参数被点名说明（stderr 含 只接受一个可选的配置文件路径参数）" grep -q "只接受一个可选的配置文件路径参数" "$TMP/err"
bash -c 'source "$1"; rl_load_release_config "$2" 1' _ "$LIB" "$TMP/need.env" >/dev/null 2>&1; RC=$?
check "rl_load_release_config <文件> 1 同样 fail-closed" test "$RC" -ne 0
bash -c 'source "$1"; rl_load_release_config' _ "$LIB" >"$TMP/out" 2>"$TMP/err"; RC=$?
check "无参调用 → 通过" test "$RC" -eq 0

echo "== 场景 9: 非法 env 值 / 目录 / 符号链接 =="
OUT=$(load "$TMP/good.env" 'ALPHAGPS_GITHUB_REMOTE=gh;rm' 2>"$TMP/err"); RC=$?
check "env 值含 ';' → 非零" test "$RC" -ne 0
check "错误点名环境变量名" grep -q "ALPHAGPS_GITHUB_REMOTE" "$TMP/err"
mkdir -p "$TMP/dir.env"
OUT=$(load "$TMP/dir.env" 2>"$TMP/err"); RC=$?
check "路径是目录 → 非零" test "$RC" -ne 0
ln -sf "$TMP/good.env" "$TMP/link.env"
OUT=$(load "$TMP/link.env" 2>"$TMP/err"); RC=$?
check "路径是符号链接 → 非零" test "$RC" -ne 0

echo "== 场景 10: 文件内容绝不被执行 =="
rm -f "$TMP/pwned"
printf 'ALPHAGPS_GITHUB_REMOTE=$(touch %s)\n' "$TMP/pwned" > "$TMP/inj.env"
load "$TMP/inj.env" >/dev/null 2>&1; RC=$?
check "命令替换值被拒" test "$RC" -ne 0
check "marker 文件未生成（未执行）" test ! -e "$TMP/pwned"
printf 'touch %s\n' "$TMP/pwned" > "$TMP/inj2.env"
load "$TMP/inj2.env" >/dev/null 2>&1; RC=$?
check "裸命令行被拒（非 KEY=VALUE）" test "$RC" -ne 0
check "marker 文件仍未生成" test ! -e "$TMP/pwned"

echo "== 场景 11: 入库示例可解析 / .gitignore 忽略真实文件 =="
OUT=$(load "$HERE/release.local.env.example" 2>"$TMP/err"); RC=$?
check "release.local.env.example 解析为默认值" test "$RC" -eq 0 -a "$OUT" == "github||"
check ".gitignore 含 /scripts/release.local.env" grep -qxF '/scripts/release.local.env' "$HERE/../.gitignore"

echo "== 场景 12: release_build.sh 接线 =="
SB=$TMP/sb12; mkdir -p "$SB/scripts"
make_test_pass "$SB/bin" "$SB/home"
export PATH="$SB/bin:$PATH"
cp -- "$HERE/release_build.sh" "$HERE/release_version_inject.sh" "$HERE/release_lib.sh" "$HERE/release_assert_apk.sh" "$SB/scripts/"
run12() { # run12 <日志> [VAR=val ...]
  local log=$1; shift
  ( cd "$SB" && env "${ENVU[@]}" HOME="$SB/home" "$@" timeout 30 bash scripts/release_build.sh 0.1.3 --allow-dirty ) > "$log" 2>&1
}
run12 "$TMP/w12a.log"; RC=$?
check "无配置文件、无环境变量 → 越过配置阶段进入签名预检（不报配置错误）" \
  bash -c 'test "$1" -ne 0 && test "$1" -ne 124 && ! grep -q "本地发布配置" "$2" && grep -q "签名预检" "$2"' _ "$RC" "$TMP/w12a.log"
printf 'EVIL=1\n' > "$SB/scripts/release.local.env"
run12 "$TMP/w12b.log"; RC=$?
check "沙箱 release.local.env 含非法键 → 非零且点名『不允许的键』" test "$RC" -ne 0 -a "$(grep -c '不允许的键' "$TMP/w12b.log")" -ge 1
check "非法键在签名预检之前终止（无『签名预检』日志）" bash -c '! grep -q "签名预检" "$1"' _ "$TMP/w12b.log"
printf 'ALPHAGPS_PRIMARY_HOST=forge.example.com:443\n' > "$SB/scripts/release.local.env"
run12 "$TMP/w12c.log"; RC=$?
check "本机文件仍留有已退役的主仓库键 → 非零且点名该键" bash -c 'test "$1" -ne 0 && grep -q "ALPHAGPS_PRIMARY_HOST" "$2"' _ "$RC" "$TMP/w12c.log"
good_file "$SB/scripts/release.local.env"
run12 "$TMP/w12d.log"; RC=$?
check "合法 release.local.env → 越过配置门禁（日志无『本地发布配置』报错，进入签名预检）" \
  bash -c '! grep -q "本地发布配置" "$1" && grep -q "签名预检" "$1"' _ "$TMP/w12d.log"
( cd "$SB" && bash scripts/release_build.sh --help ) > "$TMP/w12e.log" 2>&1; RC=$?
check "--help 退出 0 且不依赖配置" test "$RC" -eq 0

echo "== 场景 13: 变异验证（弱实现必须放行对应坏输入，证明用例有效） =="
MUTLIB=$TMP/release_lib_mut.sh
# 变异 A：字符白名单与形态校验都被删 → 远端名含 '@'（userinfo/选项注入类坏值）被放行
sed -e 's/if not CHARS.fullmatch(val):/if False:/' -e 's/if not SHAPE\[key\].fullmatch(val):/if False:/' "$LIB" > "$MUTLIB"
printf 'ALPHAGPS_GITHUB_REMOTE=a@b\n' > "$TMP/mutA2.env"
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$MUTLIB" "$TMP/mutA2.env" >/dev/null 2>&1; RC=$?
check "变异A（字符白名单+形态校验都被删）放行 'a@b'（rc=0 才证明相关用例有效）" test "$RC" -eq 0
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$LIB" "$TMP/mutA2.env" >/dev/null 2>&1; RC=$?
check "真实库拒绝同一输入" test "$RC" -ne 0
# 变异 A2：只删字符白名单 → 形态正则兜底仍拦截（纵深防御：两层各自独立生效）
sed 's/if not CHARS.fullmatch(val):/if False:/' "$LIB" > "$MUTLIB"
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$MUTLIB" "$TMP/mutA2.env" >/dev/null 2>&1; RC=$?
check "仅删字符白名单时形态正则仍拦截 'a@b'（纵深防御）" test "$RC" -ne 0
# 变异 B：重复键检查被删 → 重复键被放行
sed 's/if key in seen:/if False:/' "$LIB" > "$MUTLIB"
printf 'ALPHAGPS_GITHUB_REMOTE=github\nALPHAGPS_GITHUB_REMOTE=gh\n' > "$TMP/mutB.env"
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$MUTLIB" "$TMP/mutB.env" >/dev/null 2>&1; RC=$?
check "变异B（删重复键检查）放行重复键（rc=0）" test "$RC" -eq 0
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$LIB" "$TMP/mutB.env" >/dev/null 2>&1; RC=$?
check "真实库拒绝重复键" test "$RC" -ne 0

echo "== 场景 14: 签名 keystore/alias 可选键（库层） =="
DEF_KS=/def/home/.config/alphagps/signing/release.jks; DEF_AL=release
# sload <文件> [VAR=val ...] → 干净子 shell（HOME=/home/user）里预置默认值后加载，打印 SIGNING_KEYSTORE_PATH|SIGNING_KEY_ALIAS
sload() {
  local file=$1; shift
  env "${ENVU[@]}" \
      HOME=/home/user "$@" \
    bash -c 'source "$1"; SIGNING_KEYSTORE_PATH=$2; SIGNING_KEY_ALIAS=$3; rl_load_release_config "$4" || exit 1; printf "%s|%s\n" "$SIGNING_KEYSTORE_PATH" "$SIGNING_KEY_ALIAS"' _ "$LIB" "$DEF_KS" "$DEF_AL" "$file"
}
sign_file() { # $1=路径 $2...=追加行（原样）；先写合法配置
  local f=$1; shift; good_file "$f"; printf '%s\n' "$@" >> "$f"
}
sign_rejects() { # sign_rejects <desc> <追加行> <应被点名的键> [VAR=val ...(env)]
  local desc=$1 line=$2 key=$3; shift 3
  sign_file "$TMP/s.env" "$line"
  sload "$TMP/s.env" "$@" >"$TMP/sout" 2>"$TMP/serr"; local rc=$?
  check "拒绝: $desc" test "$rc" -ne 0
  check "拒绝: $desc → stderr 含 FAIL 且点名 $key" bash -c 'grep -q FAIL "$1" && grep -q "$2" "$1"' _ "$TMP/serr" "$key"
  check "拒绝: $desc → 无标准输出（不输出被污染的值）" test ! -s "$TMP/sout"
}
good_file "$TMP/g14.env"
OUT=$(sload "$TMP/g14.env" 2>"$TMP/err"); RC=$?
check "未配置 → 保持调用方默认 keystore/alias" test "$RC" -eq 0 -a "$OUT" == "$DEF_KS|$DEF_AL"
sign_file "$TMP/c14.env" 'ALPHAGPS_SIGNING_KEYSTORE=~/.config/custom/my.jks' 'ALPHAGPS_SIGNING_ALIAS=myalias'
OUT=$(sload "$TMP/c14.env" 2>"$TMP/err"); RC=$?
check "配置后生效：'~/' → \$HOME/，alias 取配置值" test "$RC" -eq 0 -a "$OUT" == "/home/user/.config/custom/my.jks|myalias"
sign_file "$TMP/c14b.env" 'ALPHAGPS_SIGNING_KEYSTORE=/opt/keys/release.jks'
OUT=$(sload "$TMP/c14b.env" 2>"$TMP/err"); RC=$?
check "绝对路径原样生效；只配 keystore 时 alias 仍为默认" test "$RC" -eq 0 -a "$OUT" == "/opt/keys/release.jks|$DEF_AL"
sign_file "$TMP/c14c.env" 'ALPHAGPS_SIGNING_ALIAS=only-alias.1'
OUT=$(sload "$TMP/c14c.env" 2>"$TMP/err"); RC=$?
check "只配 alias 时 keystore 仍为默认" test "$RC" -eq 0 -a "$OUT" == "$DEF_KS|only-alias.1"
OUT=$(sload "$TMP/c14.env" 'ALPHAGPS_SIGNING_ALIAS=envalias' 'ALPHAGPS_SIGNING_KEYSTORE=~/x/y.jks' 2>"$TMP/err"); RC=$?
check "env 优先于文件（env 里的 '~/' 字面量同样替换为 \$HOME/）" test "$RC" -eq 0 -a "$OUT" == "/home/user/x/y.jks|envalias"
OUT=$(sload "$TMP/c14.env" 'ALPHAGPS_SIGNING_ALIAS=' 'ALPHAGPS_SIGNING_KEYSTORE=' 2>"$TMP/err"); RC=$?
check "env 为空串视为未设置 → 取文件值" test "$RC" -eq 0 -a "$OUT" == "/home/user/.config/custom/my.jks|myalias"
OUT=$(sload "$TMP/c14.env" HOME=/home/user/ 2>"$TMP/err"); RC=$?
check "HOME 带尾部 '/' 不产生双斜杠" test "$RC" -eq 0 -a "$OUT" == "/home/user/.config/custom/my.jks|myalias"
OUT=$(sload "$TMP/c14.env" HOME=rel/home 2>"$TMP/err"); RC=$?
check "使用 '~/' 但 HOME 非绝对路径 → fail-closed" test "$RC" -ne 0 -a "$(grep -c FAIL "$TMP/err")" -ge 1
OUT=$(sload "$TMP/c14b.env" HOME=rel/home 2>"$TMP/err"); RC=$?
check "绝对 keystore 路径不依赖 HOME" test "$RC" -eq 0 -a "$OUT" == "/opt/keys/release.jks|$DEF_AL"
# 非法 keystore 值
sign_rejects "keystore 含 \$HOME 展开" 'ALPHAGPS_SIGNING_KEYSTORE=$HOME/.config/x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含 \${HOME} 展开" 'ALPHAGPS_SIGNING_KEYSTORE=${HOME}/x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore '~user/' 形式" 'ALPHAGPS_SIGNING_KEYSTORE=~root/x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 单独 '~'" 'ALPHAGPS_SIGNING_KEYSTORE=~' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 仅 '~/'（无文件名）" 'ALPHAGPS_SIGNING_KEYSTORE=~/' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 路径中间的 '~'" 'ALPHAGPS_SIGNING_KEYSTORE=/a/~/x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 相对路径" 'ALPHAGPS_SIGNING_KEYSTORE=keys/x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 前导 '-'" 'ALPHAGPS_SIGNING_KEYSTORE=-x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含 '..'（~/ 形式）" 'ALPHAGPS_SIGNING_KEYSTORE=~/../x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含 '..'（绝对形式）" 'ALPHAGPS_SIGNING_KEYSTORE=/a/../x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 空路径段 '//'" 'ALPHAGPS_SIGNING_KEYSTORE=/a//x.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 以 '/' 结尾" 'ALPHAGPS_SIGNING_KEYSTORE=/a/b/' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含空格" 'ALPHAGPS_SIGNING_KEYSTORE=~/a b.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含命令替换" 'ALPHAGPS_SIGNING_KEYSTORE=~/$(id).jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含反引号" 'ALPHAGPS_SIGNING_KEYSTORE=~/`id`.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含引号" "ALPHAGPS_SIGNING_KEYSTORE='~/x.jks'" ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含分号" 'ALPHAGPS_SIGNING_KEYSTORE=~/a;b.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含 ':'（白名单字符但形态不允许）" 'ALPHAGPS_SIGNING_KEYSTORE=~/a:b.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 含非 ASCII" 'ALPHAGPS_SIGNING_KEYSTORE=~/密钥.jks' ALPHAGPS_SIGNING_KEYSTORE
sign_rejects "keystore 空值" 'ALPHAGPS_SIGNING_KEYSTORE=' ALPHAGPS_SIGNING_KEYSTORE
# 非法 alias 值
sign_rejects "alias 含空格" 'ALPHAGPS_SIGNING_ALIAS=my alias' ALPHAGPS_SIGNING_ALIAS
sign_rejects "alias 前导 '-'（keytool 选项注入）" 'ALPHAGPS_SIGNING_ALIAS=-storepass' ALPHAGPS_SIGNING_ALIAS
sign_rejects "alias 含 '/'" 'ALPHAGPS_SIGNING_ALIAS=a/b' ALPHAGPS_SIGNING_ALIAS
sign_rejects "alias 含 ':'" 'ALPHAGPS_SIGNING_ALIAS=a:b' ALPHAGPS_SIGNING_ALIAS
sign_rejects "alias 含 \$ 展开" 'ALPHAGPS_SIGNING_ALIAS=$USER' ALPHAGPS_SIGNING_ALIAS
sign_rejects "alias 含分号" 'ALPHAGPS_SIGNING_ALIAS=a;b' ALPHAGPS_SIGNING_ALIAS
sign_rejects "alias 含非 ASCII" 'ALPHAGPS_SIGNING_ALIAS=别名' ALPHAGPS_SIGNING_ALIAS
sign_rejects "alias 空值" 'ALPHAGPS_SIGNING_ALIAS=' ALPHAGPS_SIGNING_ALIAS
sign_rejects "alias 含 '..'" 'ALPHAGPS_SIGNING_ALIAS=a..b' ALPHAGPS_SIGNING_ALIAS
sign_rejects "重复 keystore 键" 'ALPHAGPS_SIGNING_KEYSTORE=/a/x.jks
ALPHAGPS_SIGNING_KEYSTORE=/b/y.jks' ALPHAGPS_SIGNING_KEYSTORE
# 非法 env 值（经 env 通道，同样校验、点名变量）
good_file "$TMP/e14.env"
for bad in '$HOME/x.jks' '~root/x.jks' 'rel/x.jks' '/a/../b.jks' '/a b/c.jks'; do
  sload "$TMP/e14.env" "ALPHAGPS_SIGNING_KEYSTORE=$bad" >"$TMP/sout" 2>"$TMP/serr"; RC=$?
  check "env keystore 非法值 [$bad] → 非零、点名变量、无输出" \
    bash -c 'test "$1" -ne 0 && grep -q ALPHAGPS_SIGNING_KEYSTORE "$2" && test ! -s "$3"' _ "$RC" "$TMP/serr" "$TMP/sout"
done
for bad in '-x' 'a b' 'a;b' 'a/b'; do
  sload "$TMP/e14.env" "ALPHAGPS_SIGNING_ALIAS=$bad" >"$TMP/sout" 2>"$TMP/serr"; RC=$?
  check "env alias 非法值 [$bad] → 非零、点名变量、无输出" \
    bash -c 'test "$1" -ne 0 && grep -q ALPHAGPS_SIGNING_ALIAS "$2" && test ! -s "$3"' _ "$RC" "$TMP/serr" "$TMP/sout"
done
# 文件内容绝不被执行
rm -f "$TMP/pwned14"
sign_file "$TMP/inj14.env" "ALPHAGPS_SIGNING_KEYSTORE=~/\$(touch $TMP/pwned14).jks" "ALPHAGPS_SIGNING_ALIAS=\`touch $TMP/pwned14\`"
sload "$TMP/inj14.env" >/dev/null 2>&1; RC=$?
check "命令替换/反引号被拒且 marker 未生成（未执行）" test "$RC" -ne 0 -a ! -e "$TMP/pwned14"
# 变异：删形态校验后，':' 类值被放行（证明上面的 ':' 用例有效）；真实库拒绝
sed 's/if not SHAPE\[key\].fullmatch(val):/if False:/' "$LIB" > "$TMP/release_lib_mut14.sh"
printf 'ALPHAGPS_SIGNING_ALIAS=a:b\n' > "$TMP/mut14.env"
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$TMP/release_lib_mut14.sh" "$TMP/mut14.env" >/dev/null 2>&1; RC=$?
check "变异C（删形态校验）放行 alias 'a:b'（rc=0 才证明形态用例有效）" test "$RC" -eq 0
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$LIB" "$TMP/mut14.env" >/dev/null 2>&1; RC=$?
check "真实库拒绝同一输入" test "$RC" -ne 0
# 变异：删 '~/' 折叠 → 合法的 '~/' 值被拒（证明折叠分支是用例 '~/ → $HOME/' 生效所必需）
# 变异须语法有效（把折叠语句换成 pass，保持 if 体不空），并以控制组证明拒绝来自折叠缺失而非 Python 语法错误
sed 's/val = val\[1:\]/pass/' "$LIB" > "$TMP/release_lib_mut14b.sh"
printf 'ALPHAGPS_SIGNING_KEYSTORE=~/x.jks\n' > "$TMP/mut14b.env"
printf 'ALPHAGPS_SIGNING_KEYSTORE=/opt/key.jks\n' > "$TMP/mut14c.env"
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$TMP/release_lib_mut14b.sh" "$TMP/mut14b.env" >/dev/null 2>"$TMP/mut14b.err"; RC=$?
check "变异D（折叠换成 pass）拒绝合法 '~/x.jks'（rc≠0 且非 Python 语法错误，才证明折叠用例有效）" \
  bash -c 'test "$1" -ne 0 && ! grep -qi "IndentationError\|SyntaxError" "$2"' _ "$RC" "$TMP/mut14b.err"
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$TMP/release_lib_mut14b.sh" "$TMP/mut14c.env" >/dev/null 2>&1; RC=$?
check "变异D 控制组：合法绝对路径 '/opt/key.jks' 在变异库中仍通过（排除语法错误假阳性）" test "$RC" -eq 0
bash -c 'source "$1"; rl_cfg_py file "$2"' _ "$LIB" "$TMP/mut14b.env" >/dev/null 2>&1; RC=$?
check "真实库接受 '~/x.jks'" test "$RC" -eq 0

echo "== 场景 15: release_build.sh 接线（keytool 实参 / 预检前终止 / --help） =="
SB=$TMP/sb15; mkdir -p "$SB/scripts" "$SB/home/.gradle" "$SB/bin"
cp -- "$HERE/release_build.sh" "$HERE/release_version_inject.sh" "$HERE/release_lib.sh" "$HERE/release_assert_apk.sh" "$SB/scripts/"
make_test_pass "$SB/bin" "$SB/home"
# 假 keytool：只记录 argv（不记录环境，口令走 env 不会出现），然后失败以止步于签名预检
printf '#!/usr/bin/env bash\nprintf "%%s\\n" "$*" >> "%s/keytool.args"\nexit 1\n' "$SB" > "$SB/bin/keytool"
chmod +x "$SB/bin/keytool"
run15() { # run15 <日志> [VAR=val ...]
  local log=$1; shift
  rm -f "$SB/keytool.args"
  ( cd "$SB" && env "${ENVU[@]}" \
      HOME="$SB/home" PATH="$SB/bin:$PATH" "$@" \
      timeout 30 bash scripts/release_build.sh 0.1.3 --allow-dirty ) > "$log" 2>&1
}
good_file "$SB/scripts/release.local.env"
run15 "$TMP/w15a.log"; RC=$?
check "pass：keystore 缺失时报 pass 路径（\$HOME/.config/alphagps/signing/release.jks）" \
  bash -c 'test "$1" -ne 0 && grep -qF "keystore 不存在或不可读: $2/home/.config/alphagps/signing/release.jks" "$3"' _ "$RC" "$SB" "$TMP/w15a.log"
mkdir -p "$SB/home/.config/alphagps/signing" "$SB/home/.config/custom"
: > "$SB/home/.config/alphagps/signing/release.jks"; : > "$SB/home/.config/custom/my.jks"
run15 "$TMP/w15b.log"; RC=$?
check "pass：keytool 收到 pass 的 -keystore 与 -alias release" \
  bash -c 'grep -qF -- "-keystore $1/home/.config/alphagps/signing/release.jks " "$1/keytool.args" && grep -qE -- "-alias release( |$)" "$1/keytool.args"' _ "$SB"
check "默认：失败信息含 alias 'release'" grep -qF "alias 'release'" "$TMP/w15b.log"
sign_file "$SB/scripts/release.local.env" 'ALPHAGPS_SIGNING_KEYSTORE=~/.config/custom/my.jks' 'ALPHAGPS_SIGNING_ALIAS=myalias'
run15 "$TMP/w15c.log"; RC=$?
check "配置：keytool 收到 \$HOME 展开后的自定义 -keystore 与 -alias myalias" \
  bash -c 'grep -qF -- "-keystore $1/home/.config/custom/my.jks " "$1/keytool.args" && grep -qE -- "-alias myalias( |$)" "$1/keytool.args"' _ "$SB"
check "配置：不再使用默认路径/alias" bash -c '! grep -qF "alphagps/signing/release.jks" "$1/keytool.args" && ! grep -qE -- "-alias release( |$)" "$1/keytool.args"' _ "$SB"
run15 "$TMP/w15d.log" ALPHAGPS_SIGNING_ALIAS=envalias; RC=$?
check "env 覆盖文件：-alias envalias，keystore 仍取文件值" \
  bash -c 'grep -qE -- "-alias envalias( |$)" "$1/keytool.args" && grep -qF -- "-keystore $1/home/.config/custom/my.jks " "$1/keytool.args"' _ "$SB"
sign_file "$SB/scripts/release.local.env" 'ALPHAGPS_SIGNING_KEYSTORE=$HOME/.config/custom/my.jks'
run15 "$TMP/w15e.log"; RC=$?
check "非法 keystore 配置 → 非零，且在签名预检/keytool 之前终止" \
  bash -c 'test "$1" -ne 0 && grep -q "ALPHAGPS_SIGNING_KEYSTORE" "$2" && ! grep -q "签名预检" "$2" && test ! -e "$3/keytool.args"' _ "$RC" "$TMP/w15e.log" "$SB"
good_file "$SB/scripts/release.local.env"
run15 "$TMP/w15f.log" ALPHAGPS_SIGNING_ALIAS='a b'; RC=$?
check "非法 env alias → 非零且在签名预检前终止" \
  bash -c 'test "$1" -ne 0 && grep -q "ALPHAGPS_SIGNING_ALIAS" "$2" && ! grep -q "签名预检" "$2" && test ! -e "$3/keytool.args"' _ "$RC" "$TMP/w15f.log" "$SB"
( cd "$SB" && bash scripts/release_build.sh --help ) > "$TMP/w15g.log" 2>&1; RC=$?
check "--help 退出 0 并说明两个签名键" bash -c 'test "$1" -eq 0 && grep -q ALPHAGPS_SIGNING_KEYSTORE "$2" && grep -q ALPHAGPS_SIGNING_ALIAS "$2"' _ "$RC" "$TMP/w15g.log"
# 使用与旧内置值完全不同的 pass 项，验证真实 fallback 及覆盖优先级。
printf '%s\n' '~/.config/custom/frompass.jks' > "$SB/home/.fake-pass/store-file"
printf '%s\n' pass-alias > "$SB/home/.fake-pass/key-alias"
: > "$SB/home/.config/custom/frompass.jks"
run15 "$TMP/w15pass.log"; RC=$?
check "未覆盖时使用 pass 中的路径和 alias" bash -c 'grep -qF -- "-keystore $1/home/.config/custom/frompass.jks " "$1/keytool.args" && grep -qE -- "-alias pass-alias( |$)" "$1/keytool.args"' _ "$SB"
sign_file "$SB/scripts/release.local.env" 'ALPHAGPS_SIGNING_KEYSTORE=~/.config/custom/my.jks' 'ALPHAGPS_SIGNING_ALIAS=myalias'
run15 "$TMP/w15override.log" ALPHAGPS_SIGNING_KEYSTORE='~/.config/alphagps/signing/release.jks' ALPHAGPS_SIGNING_ALIAS=envalias; RC=$?
check "环境覆盖文件，二者均覆盖不同的 pass 值" bash -c 'grep -qF -- "-keystore $1/home/.config/alphagps/signing/release.jks " "$1/keytool.args" && grep -qE -- "-alias envalias( |$)" "$1/keytool.args"' _ "$SB"

echo "== 场景 16: pass 唯一来源及缺失 fail-closed =="
good_file "$SB/scripts/release.local.env"
# 系统环境与旧 properties 故意设为不同值：keytool 只能看见 pass 的口令。
mkdir -p "$SB/home/.gradle"
printf 'DSH_KEYSTORE_PASSWORD=old-properties-secret\nDSH_KEY_PASSWORD=old-properties-key\n' > "$SB/home/.gradle/gradle.properties"
cat > "$SB/bin/keytool" <<'KEYTOOL'
#!/usr/bin/env bash
printf '%s\n' "$*" > "$HOME/keytool.argv"
[[ ${KS_PASS:-} == fake-store-password && -z ${DSH_KEYSTORE:-} && -z ${DSH_KEY_ALIAS:-} ]] && : > "$HOME/pass-env-ok"
exit 1
KEYTOOL
chmod +x "$SB/bin/keytool"
run15 "$TMP/w16.log" DSH_KEYSTORE=wrong DSH_KEY_ALIAS=wrong DSH_KEYSTORE_PASSWORD=wrong DSH_KEY_PASSWORD=wrong KS_PASS=wrong
check "keytool 通过 env 收到 pass 口令，旧路径和 alias 环境已清除" test -e "$SB/home/pass-env-ok"
check "假口令不进入 keytool argv 或日志" bash -c '! grep -qE "fake-store-password|fake-key-password|old-properties-secret|old-properties-key" "$1" "$2"' _ "$SB/home/keytool.argv" "$TMP/w16.log"
for entry in store-file store-password key-alias key-password; do
  mv "$SB/home/.fake-pass/$entry" "$SB/home/.fake-pass/$entry.saved"
  run15 "$TMP/w16-$entry.log" DSH_KEYSTORE_PASSWORD=wrong DSH_KEY_PASSWORD=wrong; RC=$?
  check "缺少 $entry 时明确报错且不回退旧凭据" bash -c 'test "$1" -ne 0 && grep -qF "pass android/release-shared/$2" "$3" && ! grep -q "keytool 校验失败" "$3"' _ "$RC" "$entry" "$TMP/w16-$entry.log"
  mv "$SB/home/.fake-pass/$entry.saved" "$SB/home/.fake-pass/$entry"
done
# 受限 PATH 中只提供启动和配置解析所需的命令，彻底隔离系统 pass。
mkdir -p "$SB/nopass"
for tool in readlink dirname python3; do ln -s "$(command -v "$tool")" "$SB/nopass/$tool"; done
( cd "$SB" && env -u ALPHAGPS_SIGNING_KEYSTORE -u ALPHAGPS_SIGNING_ALIAS HOME="$SB/home" PATH="$SB/nopass" /bin/bash scripts/release_build.sh 0.1.3 --allow-dirty ) > "$TMP/w16-missing.log" 2>&1; RC=$?
check "无 pass 命令时报清晰错误且 fail-closed" bash -c 'test "$1" -ne 0 && grep -q "未找到 pass 命令" "$2"' _ "$RC" "$TMP/w16-missing.log"
printf '#!/usr/bin/env bash\nprintf "SHA256: 00:11:22:33\\n"\n' > "$SB/bin/keytool"
chmod +x "$SB/bin/keytool"
run15 "$TMP/w16-pin.log"; RC=$?
check "不同证书 SHA256 仍被钉定门禁拒绝" bash -c 'test "$1" -ne 0 && grep -q "证书 SHA256 与钉定值不一致" "$2"' _ "$RC" "$TMP/w16-pin.log"

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
