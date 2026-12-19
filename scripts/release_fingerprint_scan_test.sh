#!/usr/bin/env bash
# release_fingerprint_scan_test.sh —— GitHub 推送前指纹扫描器（release_fingerprint_scan.py）自测。
#
# 覆盖发版用的默认模式（全部可达对象）与推送钩子用的 --new-only（只把新增 Git 对象上的命中
# 算数，场景 10）。纯离线：只在 mktemp 出来的临时 git 仓库上运行扫描器的副本，不访问网络，
# 不读写本仓库的工作树，也不读取本机真实指纹文件（副本放在临时目录，默认指纹文件路径随之落在那里）。
# 合成的敏感值全部由变量拼接而成：本文件的原始字节里没有完整的主机端口、邮箱、私钥头或
# token 字面量，也没有带新后缀的「路径冒号行号」字面量，否则真实仓库的扫描会命中本自测。
#
# 每条反例相对正例只改一个条件。扫描输出只报告类别与对象 ID，每条反例同时断言输出不含
# 合成值。最后对扫描器做定点变异（放宽后缀、跳过精确指纹、去掉路径或边界条件、删掉单条
# 规则），确认对应的正反例能识破这些削弱。
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
# shellcheck source=release_test_pass_stub.sh
source "$HERE/release_test_pass_stub.sh"
sb_git_hermetic   # 测试进程内的 git 也不读宿主全局/系统配置（钩子、忽略规则、签名设置只来自夹具自己）
SCAN_SRC=$HERE/release_fingerprint_scan.py
TMP=$(mktemp -d)
sb_git_root "$TMP"   # 可信夹具根：sb_git_init 只在本次 mktemp 的目录之下建仓库
trap 'rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0
check() {
  local desc=$1; shift
  if "$@"; then PASS=$((PASS + 1)); echo "ok   - $desc"
  else FAILED=$((FAILED + 1)); echo "FAIL - $desc"; fi
}

# 被测对象是扫描器副本：默认指纹文件随副本落在临时目录，读不到本机真实配置。
SCAN=$TMP/tool/release_fingerprint_scan.py
mkdir -p "${SCAN%/*}"
cp -- "$SCAN_SRC" "$SCAN"
OUT=$TMP/scan.out
RC=1

# ---- 合成值（片段拼接，见文件头）----
DOT='.'
TAG_USER=scan-fixture
HP="storage${DOT}internal:19379"
MAIL="release-example@teams${DOT}internal"
IP4="10${DOT}9${DOT}8${DOT}7:8080"
IP6_PORT=8443
IP6="[fe80::1]:${IP6_PORT}"
PEM_HEAD='-----BEGIN '
KEY_TAIL='KEY-----'
PEM_PLAIN="PRIVATE ${KEY_TAIL}"
BODY='FAKEfake0123456789FAKEfake0123456789FAKEfake0123456789FAKEfake0123456789'
AWS_REST='AABCDEFGHIJKLMNO'
sub() { printf '%s' "${BODY:0:$1}"; }
T_GITHUB="ghp_$(sub 36)"
T_GITHUB_LEGACY_INST="ghs_$(sub 36)"
T_GITHUB_INST="ghs_1234567_${BODY:0:12}.${BODY:0:20}.${BODY:0:24}"
T_GITHUB_FINE="github_pat_$(sub 22)_$(sub 59)"
T_GITLAB="glpat-$(sub 20)"
T_AWS="ASIA${AWS_REST}"
T_GOOGLE="AIza$(sub 35)"
T_STRIPE="sk_live_$(sub 24)"
T_NPM="npm_$(sub 36)"
T_SENDGRID="SG.$(sub 22).$(sub 43)"
T_OPENAI="sk-$(sub 20)T3BlbkFJ$(sub 20)"
T_OPENAI_PROJ="sk-proj-$(sub 20)T3BlbkFJ$(sub 20)"
T_OPENAI_SVC="sk-svcacct-$(sub 20)T3BlbkFJ$(sub 20)"
T_OPENAI_ADMIN="sk-admin-$(sub 20)T3BlbkFJ$(sub 20)"
FP_PRODUCT='Sandbox Fingerprint Product'
FP_OTHER='Other Placeholder Product'
PATH_FP=placeholder-product-x

# ---- 夹具与扫描助手 ----
newrepo() { sb_git_init -b main "$1"; }
rev() { git -C "$1" rev-parse "${2:-HEAD}"; }
commit() {  # commit <仓库> <说明>
  git -C "$1" add -A
  git -C "$1" -c user.name=fixture -c user.email=fixture@repo -c commit.gpgsign=false \
    -c core.hooksPath=/dev/null commit -q -m "$2"
}
put() { local file=$1; shift; mkdir -p "$(dirname "$file")"; printf '%s' "$@" > "$file"; }
ref() { printf '%s:%s' "$1" "$2"; }    # 源码引用文本：路径、冒号、行号
mdref() { printf '见 `%s`。' "$1"; }   # 反引号独占的 Markdown 源码引用
with_tool() { put "$R/docs/tool${DOT}py" '# fixture' $'\n'; }
with_ref() { put "$R/README.md" "$(mdref "$REF")" $'\n'; }
REF=$(ref "docs/tool${DOT}py" 3)       # 合法引用：目标受跟踪、反引号闭合、带行号

# build <名称> <写入函数>：临时仓库按写入函数准备并提交；仓库路径存入 R。
build() {
  R=$TMP/$1
  newrepo "$R"
  "$2"
  commit "$R" fixture
}
# scan <扫描器> [--fp <指纹文件>] <根对象>...：在 R 仓库内运行，输出写入 OUT，退出码存 RC。
scan() {
  local scanner=$1; shift
  local fp=()
  if [[ ${1:-} == --fp ]]; then fp=("ALPHAGPS_FINGERPRINTS_FILE=$2"); shift 2; fi
  : > "$OUT"
  if ((${#fp[@]})); then
    (cd "$R" && env "${fp[@]}" python3 -B "$scanner" "$@" > "$OUT" 2>&1)
  else
    (cd "$R" && env -u ALPHAGPS_FINGERPRINTS_FILE python3 -B "$scanner" "$@" > "$OUT" 2>&1)
  fi
  RC=$?
}
ok_pass() { [[ $RC -eq 0 ]] && has 'GitHub 指纹扫描通过'; }
has() { grep -Fq -- "$1" "$OUT"; }
lacks() { ! has "$1"; }
hit() { [[ $RC -ne 0 ]] && has "$1 命中 ($2 "; }   # hit <类别> <对象类型>
refused() { [[ $RC -ne 0 ]] && has "$1"; }          # 扫描拒绝运行并给出预期文字
same_blob() { [[ $(git -C "$R" rev-parse "HEAD:$1") == "$(git -C "$R" rev-parse "HEAD:$2")" ]]; }
# positive <名称> <说明> <写入函数>：扫描 HEAD 必须通过。
positive() {
  build "$1" "$3"
  scan "$SCAN" "$(rev "$R")"
  check "$2" ok_pass
}
# negative <名称> <说明> <类别> <对象类型> <写入函数> [<不得回显的合成值>...]：
# 扫描 HEAD 必须失败并报告「<类别> 命中 (<对象类型>」，且输出不含给定的合成值。
negative() {
  local name=$1 desc=$2 category=$3 kind=$4 writer=$5 value
  build "$name" "$writer"
  scan "$SCAN" "$(rev "$R")"
  check "$desc" hit "$category" "$kind"
  shift 5
  for value in "$@"; do check "$desc（输出不回显合成值）" lacks "$value"; done
}

# ---- 夹具写入函数（在 R 指向的临时仓库里写文件；引用文本一律现拼）----
w_plain() { put "$R/README.md" 'plain readme' $'\n'; }
w_with_ref_only() { with_ref; }
w_legal() { with_tool; with_ref; }
w_bare() { with_tool; put "$R/README.md" "$(mdref "$REF")" $'\n' "同下：${REF}。" $'\n'; }
w_missing() { put "$R/README.md" "$(mdref "docs/missing${DOT}py:3")" $'\n'; }
w_unclosed() { put "$R/README.md" '见 `'"$REF"'。' $'\n'; }
w_escaped() { put "$R/README.md" '见 \`'"$REF"'\`。' $'\n'; }
w_dbtick() { with_tool; put "$R/README.md" '见 ``'"$REF"'``。' $'\n'; }
w_oddtick() { with_tool; put "$R/README.md" '`x`'"$REF"'`。' $'\n'; }
w_scheme() { put "$R/README.md" '见 `https://docs/tool'"${DOT}py:3"'`。' $'\n'; }
w_userinfo() { put "$R/README.md" '见 `alice:pw@docs/tool'"${DOT}py:3"'`。' $'\n'; }
w_proto() { put "$R/README.md" '见 `//docs/tool'"${DOT}py:3"'`。' $'\n'; }
w_query() { put "$R/README.md" "$(mdref "$(ref "docs/tool${DOT}py" '3?x=1')")" $'\n'; }
w_parent() { put "$R/README.md" '见 `docs/../tool'"${DOT}py:3"'`。' $'\n'; }
w_abs() { put "$R/README.md" '见 `/docs/tool'"${DOT}py:3"'`。' $'\n'; }
w_root() {
  put "$R/build${DOT}gradle${DOT}kts" '// fixture' $'\n'
  put "$R/README.md" "$(mdref "build${DOT}gradle${DOT}kts:5")" $'\n'
}
w_case() { with_tool; put "$R/README.md" "$(mdref "docs/Tool${DOT}py:3")" $'\n'; }
w_symlink() { mkdir -p "$R/docs"; ln -s target "$R/docs/link${DOT}py"; put "$R/README.md" "$(mdref "docs/link${DOT}py:3")" $'\n'; }
w_dir() { put "$R/docs/dir${DOT}py/keep.txt" 'plain' $'\n'; put "$R/README.md" "$(mdref "docs/dir${DOT}py:3")" $'\n'; }
w_notmd() { with_tool; put "$R/NOTES.txt" "$(mdref "$REF")" $'\n'; }
w_shared() { with_tool; w_notmd; with_ref; }
w_shared_md() { with_tool; with_ref; put "$R/docs/guide.md" "$(mdref "$REF")" $'\n'; }
w_ipv4() { put "$R/README.md" '地址 `'"$IP4"'`。' $'\n'; }
w_ipv6() { put "$R/README.md" '地址 `'"$IP6"'`。' $'\n'; }
w_sameline() { with_tool; put "$R/README.md" "$(mdref "$REF")" "与 ${HP}。" $'\n'; }
w_line2_legal() { with_tool; put "$R/README.md" '首行说明。' $'\n' "$(mdref "$REF")" $'\n'; }
w_line2_url() { with_tool; put "$R/README.md" '首行说明。' $'\n' '见 `https://docs/tool'"${DOT}py:3"'`。' $'\n'; }
w_line2_host_url() { with_tool; put "$R/README.md" '首行说明。' $'\n' '见 `https://'"${HP}"'/docs/tool'"${DOT}py:3"'`。' $'\n'; }
w_nested_tick() { with_tool; put "$R/README.md" '见 ``prefix `'"$REF"'` suffix``。' $'\n'; }
w_even_bs() { with_tool; put "$R/README.md" '\\`'"$REF"'`' $'\n'; }
w_odd_bs_line2() { with_tool; put "$R/README.md" '首行说明。' $'\n' '\`'"$REF"'`' $'\n'; }
w_fenced_md() { with_tool; put "$R/README.md" '```markdown' $'\n' "$(mdref "$REF")" $'\n' '```' $'\n'; }
w_blank_split() { with_tool; put "$R/README.md" '见 `'"$REF" $'\n\n' 'end`' $'\n'; }
w_indented_code() { with_tool; put "$R/README.md" "    $(mdref "$REF")" $'\n'; }
w_list_fenced() { with_tool; put "$R/README.md" '- ```markdown' $'\n' "  $(mdref "$REF")" $'\n' '  ```' $'\n'; }
w_list_fenced_tilde() { with_tool; put "$R/README.md" '- ~~~markdown' $'\n' "  $(mdref "$REF")" $'\n' '  ~~~' $'\n'; }
w_html_comment_block() { with_tool; put "$R/README.md" '<!--' $'\n' "$(mdref "$REF")" $'\n' '-->' $'\n'; }
w_html_comment_inline() { with_tool; put "$R/README.md" "正文 <!-- $(mdref "$REF") --> 结束。" $'\n'; }
w_atx_after_unclosed() { with_tool; put "$R/README.md" '段落末尾未闭合 `tick' $'\n' "## $(mdref "$REF")" $'\n'; }
w_bq_unclosed_fence_exit() { with_tool; put "$R/README.md" '> ```markdown' $'\n' '> inside' $'\n\n' "$(mdref "$REF")" $'\n'; }
w_bq_unclosed_html_exit() { with_tool; put "$R/README.md" '> <!--' $'\n' '> hidden' $'\n\n' "$(mdref "$REF")" $'\n'; }
w_bq_tab_ref() { with_tool; put "$R/README.md" $'>\t'"$(mdref "$REF")" $'\n'; }
w_para_then_bq() { with_tool; put "$R/README.md" '段落未闭合 `tick' $'\n' "> $(mdref "$REF")" $'\n'; }
w_bq_setext() { with_tool; put "$R/README.md" '> 段落 `tick' $'\n' '> ===' $'\n' "> $(mdref "$REF")" $'\n'; }
w_list_5spaces() { with_tool; put "$R/README.md" "-     $(mdref "$REF")" $'\n'; }
w_nested_list_tilde() { with_tool; put "$R/README.md" '- - ~~~markdown' $'\n' "    $(mdref "$REF")" $'\n' '    ~~~' $'\n'; }
w_list_bq_tilde() { with_tool; put "$R/README.md" '- > ~~~markdown' $'\n' "  > $(mdref "$REF")" $'\n' '  > ~~~' $'\n'; }
w_nested_bq_tilde() { with_tool; put "$R/README.md" '> > ~~~markdown' $'\n' "> > $(mdref "$REF")" $'\n' '> > ~~~' $'\n'; }
w_top_fence_lit_bq() { with_tool; put "$R/README.md" '~~~markdown' $'\n' '> ~~~' $'\n' "$(mdref "$REF")" $'\n' '~~~' $'\n'; }
w_html_div() { with_tool; put "$R/README.md" '<div>' $'\n' "$(mdref "$REF")" $'\n' '</div>' $'\n'; }
w_html_pi() { with_tool; put "$R/README.md" "<?xml $(mdref "$REF") ?>" $'\n'; }
w_html_cdata() { with_tool; put "$R/README.md" '<![CDATA[' $'\n' "$(mdref "$REF")" $'\n' ']]>' $'\n'; }
w_html_inline_attr() { with_tool; put "$R/README.md" '正文 <span title="'"$(mdref "$REF")"'">x</span> 结束。' $'\n'; }
w_para_2dot_cont() { with_tool; put "$R/README.md" '段落未闭合 `tick' $'\n' "2. $(mdref "$REF")" $'\n'; }
w_bq_lazy_setext_unclosed() { with_tool; put "$R/README.md" '> 段落未闭合 `tick' $'\n' '===' $'\n' "> $(mdref "$REF")" $'\n'; }
w_link_ref_after() { with_tool; put "$R/README.md" '[demo]: https://example.com' $'\n' "$(mdref "$REF")" $'\n'; }
w_link_text_ref() { with_tool; put "$R/README.md" "[$(printf '`%s`' "$REF")](https://example.com)" $'\n'; }
w_html_unclosed_comment_inline() { with_tool; put "$R/README.md" "正文 <!-- 见 \`$REF\`" $'\n'; }
w_html_short_comment() { with_tool; put "$R/README.md" "正文 <!--> 见 \`$REF\`" $'\n'; }
w_html_short3_comment() { with_tool; put "$R/README.md" "正文 <!---> 见 \`$REF\`" $'\n'; }
w_html_type7_blank() { with_tool; put "$R/README.md" '<custom-tag>' $'\n\n' "$(mdref "$REF")" $'\n'; }
w_html_type7_before_blank() { with_tool; put "$R/README.md" '<custom-tag>' $'\n' "$(mdref "$REF")" $'\n\n' 'end' $'\n'; }
w_cjk_999_def() { with_tool; local lbl; lbl=$(python3 -c 'print("汉" * 999)'); put "$R/README.md" "[${lbl}]: \`$REF\`" $'\n'; }
w_cjk_1000_notdef() { with_tool; local lbl; lbl=$(python3 -c 'print("汉" * 1000)'); put "$R/README.md" "[${lbl}]: \`$REF\`" $'\n'; }
w_greek_casefold_fullref() { with_tool; put "$R/README.md" '[ς]: https://example.com' $'\n\n' "[outer [x][Σ]](\`$REF\`)" $'\n'; }
w_atx_no_refdef() { with_tool; put "$R/README.md" "# [demo]: \`$REF\`" $'\n'; }
w_atx_no_register_outer() { with_tool; put "$R/README.md" '# [atx]: https://example.com' $'\n\n' "[outer [x][atx]](\`$REF\`)" $'\n'; }
w_setext_after_def() { with_tool; put "$R/README.md" '[s]: https://example.com' $'\n' 'Heading' $'\n' '===' $'\n' "[outer [s]](\`$REF\`)" $'\n'; }
w_nbsp_same_match() { with_tool; put "$R/README.md" $'[\xc2\xa0inner\xc2\xa0]: https://example.com' $'\n\n' $'[outer [\xc2\xa0inner\xc2\xa0]]'"(\`$REF\`)" $'\n'; }
w_nbsp_mismatch() { with_tool; put "$R/README.md" '[inner]: https://example.com' $'\n\n' $'[outer [\xc2\xa0inner\xc2\xa0]]'"(\`$REF\`)" $'\n'; }
w_ascii_space_match() { with_tool; put "$R/README.md" '[inner]: https://example.com' $'\n\n' "[outer [ inner ]](\`$REF\`)" $'\n'; }
w_inline_tail_fail_shortcut() { with_tool; put "$R/README.md" '[inner]: https://example.com' $'\n\n' "[outer [inner](bad text)](\`$REF\`)" $'\n'; }
w_valid_inline_wins() { with_tool; put "$R/README.md" '[inner]: /reference' $'\n\n' "[inner](\`$REF\`)" $'\n'; }
w_fullref_undef_blocks_shortcut() { with_tool; put "$R/README.md" '[inner]: https://example.com' $'\n\n' "[outer [inner][undefined]](\`$REF\`)" $'\n'; }
w_nested_shortcut_link() { with_tool; put "$R/README.md" '[inner]: https://example.com' $'\n\n' "[outer [inner]](\`$REF\`)" $'\n'; }
w_nested_collapsed_link() { with_tool; put "$R/README.md" '[inner]: https://example.com' $'\n\n' "[outer [inner][]](\`$REF\`)" $'\n'; }
w_nested_img_active() { with_tool; put "$R/README.md" '[img]: https://example.com' $'\n\n' "[outer ![img]](\`$REF\`)" $'\n'; }
w_fullref_undef_span() { with_tool; put "$R/README.md" '[def]: https://example.com' $'\n\n' "[x][\`$REF\`]" $'\n'; }
w_link_ref_def() { with_tool; put "$R/README.md" "[demo]: \`$REF\`" $'\n'; }
w_link_ref_def_bq_title() { with_tool; put "$R/README.md" '> [demo]:' $'\n' '> https://example.com' $'\n' '> "'"\`$REF\`"'"' $'\n'; }
w_inline_link_dest() { with_tool; put "$R/README.md" "[text](\`$REF\`)" $'\n'; }
w_inline_link_title() { with_tool; put "$R/README.md" '[text](https://example.com "'"\`$REF\`"'")' $'\n'; }
w_inline_img_dest() { with_tool; put "$R/README.md" "![alt](\`$REF\`)" $'\n'; }
w_inline_img_title() { with_tool; put "$R/README.md" '![alt](https://example.com "'"\`$REF\`"'")' $'\n'; }
w_thematic_star_indented() { with_tool; put "$R/README.md" '* * *' $'\n' "    $(mdref "$REF")" $'\n'; }
w_thematic_dash_bq_indented() { with_tool; put "$R/README.md" '> - - -' $'\n' ">     $(mdref "$REF")" $'\n'; }
w_bq_lazy_invalid_fence() { with_tool; put "$R/README.md" '> 段落 `open' $'\n' '```a`'"$REF"'`' $'\n'; }
w_html_pre_blank() { with_tool; put "$R/README.md" '<pre>' $'\n\n' "$(mdref "$REF")" $'\n' '</pre>' $'\n'; }
w_html_decl_lower_closed() { with_tool; put "$R/README.md" '<!doctype html>' $'\n' "$(mdref "$REF")" $'\n'; }
w_html_decl_lower_blk() { with_tool; put "$R/README.md" '<!doctype html' $'\n' "$(mdref "$REF")" $'\n' '>' $'\n'; }
w_html_decl_lower_inline() { with_tool; put "$R/README.md" "正文 <!doctype \`$REF\`> 结束。" $'\n'; }
w_md_symlink() { with_tool; ln -s "$(mdref "$REF")" "$R/link.md"; }
w_sameline_url() { with_tool; put "$R/README.md" "$(mdref "$REF")" " 与 https://${REF}" $'\n'; }
w_pathfp() { put "$R/docs/${PATH_FP}.txt" 'plain' $'\n'; }
w_home() { put "$R/notes.txt" 'path=/home/'"$TAG_USER"'/x' $'\n'; }
w_fp_product() { put "$R/README.md" "product: ${FP_PRODUCT}" $'\n'; }
w_fp_other() { put "$R/README.md" "product: ${FP_OTHER}" $'\n'; }
w_pem_plain() { put "$R/old.txt" "${PEM_HEAD}${PEM_PLAIN}" $'\n'; }
w_pem_rsa() { put "$R/old.txt" "${PEM_HEAD}RSA ${PEM_PLAIN}" $'\n'; }
w_pem_ssh() { put "$R/old.txt" "${PEM_HEAD}OPENSSH ${PEM_PLAIN}" $'\n'; }
w_pem_enc() { put "$R/old.txt" "${PEM_HEAD}ENCRYPTED ${PEM_PLAIN}" $'\n'; }
w_pem_ec() { put "$R/old.txt" "${PEM_HEAD}EC ${PEM_PLAIN}" $'\n'; }
w_pem_pgp() { put "$R/old.txt" "${PEM_HEAD}PGP ${PEM_PLAIN%-----} BLOCK-----" $'\n'; }
w_pem_split() { put "$R/old.txt" "${PEM_HEAD}" $'\n' "RSA ${PEM_PLAIN}" $'\n'; }
w_pubkey() { put "$R/notes.txt" "${PEM_HEAD}PUBLIC ${KEY_TAIL}" $'\n' "${PEM_HEAD}CERTIFICATE-----" $'\n'; }
w_github() { put "$R/leak.txt" 'token='"$T_GITHUB" $'\n'; }
w_github_legacy_inst() { put "$R/leak.txt" 'token='"$T_GITHUB_LEGACY_INST" $'\n'; }
w_github_inst() { put "$R/leak.txt" 'token='"$T_GITHUB_INST" $'\n'; }
w_github_fine() { put "$R/leak.txt" 'token='"$T_GITHUB_FINE" $'\n'; }
w_gitlab() { put "$R/leak.txt" 'token='"$T_GITLAB" $'\n'; }
w_aws() { put "$R/leak.txt" 'key='"$T_AWS" $'\n'; }
w_google() { put "$R/leak.txt" 'key='"$T_GOOGLE" $'\n'; }
w_stripe() { put "$R/leak.txt" 'key='"$T_STRIPE" $'\n'; }
w_npm() { put "$R/leak.txt" 'token='"$T_NPM" $'\n'; }
w_sendgrid() { put "$R/leak.txt" 'key='"$T_SENDGRID" $'\n'; }
w_openai() { put "$R/leak.txt" 'key='"$T_OPENAI" $'\n'; }
w_openai_proj() { put "$R/leak.txt" 'key='"$T_OPENAI_PROJ" $'\n'; }
w_openai_svc() { put "$R/leak.txt" 'key='"$T_OPENAI_SVC" $'\n'; }
w_openai_admin() { put "$R/leak.txt" 'key='"$T_OPENAI_ADMIN" $'\n'; }
w_openai_nonkey_long() { put "$R/notes.txt" 'id1=sk-proj-ordinary_long_hyphenated_test_identifier_over_forty_eight_chars_01' $'\n' 'id2=sk-svcacct-ordinary_long_hyphenated_test_identifier_over_forty_eight_chars_02' $'\n' 'id3=sk-admin-ordinary_long_hyphenated_test_identifier_over_forty_eight_chars_03' $'\n'; }
w_token_boundary() { put "$R/leak.txt" 'x'"$T_GITHUB" $'\n'; }
w_token_boundary_inst() { put "$R/leak.txt" 'x'"$T_GITHUB_INST" $'\n' '_'"$T_GITHUB_INST" $'\n' 'x'"$T_GITHUB_LEGACY_INST" $'\n' '_'"$T_GITHUB_LEGACY_INST" $'\n'; }
w_token_boundary_openai() { put "$R/leak.txt" 'x'"$T_OPENAI_PROJ" $'\n' '_'"$T_OPENAI_PROJ" $'\n' '_'"$T_OPENAI_SVC" $'\n' '-'"$T_OPENAI_ADMIN" $'\n' '_'"$T_OPENAI_ADMIN" $'\n'; }
w_token_short() {
  put "$R/leak.txt" 'ghp_'"$(sub 10)" $'\n' 'sk-proj-short' $'\n' 'sk-admin-short' $'\n' 'ghs_123_ab.cd.ef' $'\n' \
    'sk-'"$(sub 19)"'T3BlbkFJ'"$(sub 20)" $'\n' 'sk-'"$(sub 20)"'T3BlbkFJ'"$(sub 19)" $'\n' \
    'sk-proj-'"$(sub 19)"'T3BlbkFJ'"$(sub 20)" $'\n' 'sk-proj-'"$(sub 20)"'T3BlbkFJ'"$(sub 19)" $'\n' \
    'sk-svcacct-'"$(sub 19)"'T3BlbkFJ'"$(sub 20)" $'\n' 'sk-svcacct-'"$(sub 20)"'T3BlbkFJ'"$(sub 19)" $'\n' \
    'sk-admin-'"$(sub 19)"'T3BlbkFJ'"$(sub 20)" $'\n' 'sk-admin-'"$(sub 20)"'T3BlbkFJ'"$(sub 19)" $'\n'
}
fpfile() { rm -f -- "$FPX"; printf 'FINGERPRINT=%s\n' "$1" > "$FPX"; }   # 只含一条指纹的有效配置
# 坏配置写入 FPX。
cfg_empty() { : > "$FPX"; }
cfg_comment() { printf '# 仅注释\n\n' > "$FPX"; }
cfg_cr() { printf 'FINGERPRINT=alpha\r\n' > "$FPX"; }
cfg_nul() { printf 'FINGERPRINT=alpha\0\n' > "$FPX"; }
cfg_key() { printf 'FP=alpha\n' > "$FPX"; }
cfg_trailing() { printf 'FINGERPRINT=alpha\nFINGERPRINT=beta \n' > "$FPX"; }
cfg_leading() { printf 'FINGERPRINT= alpha\n' > "$FPX"; }
cfg_quotes() { printf 'FINGERPRINT="alpha"\n' > "$FPX"; }
cfg_backslash() { printf 'FINGERPRINT=al\\pha\n' > "$FPX"; }
cfg_backtick() { printf 'FINGERPRINT=al`pha\n' > "$FPX"; }
cfg_dollar() { printf 'FINGERPRINT=$HOME\n' > "$FPX"; }
cfg_control() { printf 'FINGERPRINT=al\001pha\n' > "$FPX"; }
cfg_dup() { printf 'FINGERPRINT=Alpha\nFINGERPRINT=alpha\n' > "$FPX"; }
cfg_missing() { :; }
cfg_dir() { mkdir -p "$FPX"; }
cfg_dangling() { ln -s "$TMP/nowhere" "$FPX"; }
cfg_nonutf8() { printf 'FINGERPRINT=al\xffpha\n' > "$FPX"; }

echo "== 场景 1: 干净仓库、未配置指纹文件、非法根对象 =="
R=$TMP/clean; newrepo "$R"; put "$R/README.md" 'plain readme' $'\n'; commit "$R" init
CLEAN=$(rev "$R")
scan "$SCAN" "$CLEAN"
check "干净仓库通过" ok_pass
check "没有指纹文件时标明仅通用模式" has '仅通用模式'
check "被测扫描器与仓库内的扫描器逐字节一致" cmp -s "$SCAN_SRC" "$SCAN"
scan "$SCAN"
check "没有根对象时拒绝运行" refused '待推送 Git 对象 ID 非法'
scan "$SCAN" not-an-object-id
check "根对象不是完整对象 ID 时拒绝运行" refused '待推送 Git 对象 ID 非法'

echo "== 场景 2: Markdown 源码引用正例（目标受跟踪、反引号闭合、带行号）=="
R=$TMP/md-ok; newrepo "$R"
for suffix in kts toml txt py sh cpp cmake; do
  put "$R/docs/tool.$suffix" '# fixture' $'\n'
  put "$R/guide-$suffix.md" "$(mdref "$(ref "docs/tool.$suffix" 4)")" $'\n'
  commit "$R" "suffix $suffix"
  scan "$SCAN" "$(rev "$R")"
  check "新增后缀 .${suffix} 按受跟踪路径与代码跨度放行" ok_pass
done
for legacy_suffix in kt md xml properties; do
  put "$R/legacy-$legacy_suffix.md" "$(ref "docs/tool.$legacy_suffix" 4)" $'\n'
  commit "$R" "legacy $legacy_suffix"
  scan "$SCAN" "$(rev "$R")"
  check "历史兼容后缀 .${legacy_suffix} 照常放行" ok_pass
done
put "$R/docs/TOOL.PY" '# fixture' $'\n'
put "$R/guide-case.md" "$(mdref "$(ref docs/TOOL.PY 4)")" $'\n'
put "$R/build.gradle.kts" '// fixture' $'\n'
put "$R/guide-root.md" "$(mdref "$(ref ./build.gradle.kts 5)")" $'\n'
put "$R/docs/run.sh" '#!/bin/sh' $'\n'; chmod +x "$R/docs/run.sh"
put "$R/docs/nested/guide.md" "$(mdref "$(ref docs/run.sh 2)")"与"$(mdref "$REF")" $'\n'
commit "$R" more
scan "$SCAN" "$(rev "$R")"
check "大小写与受跟踪路径一致的大写后缀引用放行" ok_pass
check "根目录文件写成显式点斜线时放行" ok_pass
check "目标是可执行文件（100755）时放行" ok_pass
check "子目录里的 Markdown 按仓库根相对路径引用、一行两处引用放行" ok_pass
positive dbtick "双反引号代码跨度里的引用同样放行" w_dbtick
positive line2ok "非首行（第二行）有效 Markdown 引用放行" w_line2_legal
check "核对 line2ok 夹具确实包含真实 LF 换行（>= 2 行）" test "$(wc -l < "$R/README.md")" -ge 2
positive atxafter "前段落末尾未闭合反引号后接 ATX 标题，标题内有效引用独立成跨度并放行" w_atx_after_unclosed
positive bqfenceexit "引用块内未闭合围栏退出容器后，外层正文有效引用放行" w_bq_unclosed_fence_exit
positive bqhtmlexit "引用块内未闭合 HTML 注释退出容器后，外层正文有效引用放行" w_bq_unclosed_html_exit
positive bqtabref "引用符后接 Tab 的有效行内引用放行" w_bq_tab_ref
positive parabq "前段落未闭合反引号后新起引用块，引用块内有效引用放行" w_para_then_bq
positive bqsetext "同容器内 Setext 下划线闭合前段未闭合反引号后，后续有效引用放行" w_bq_setext
positive evenbs "开反引号前偶数个反斜杠（\\\\\`）不转义，正常成跨度并放行" w_even_bs
positive linkrefafter "链接引用定义结束后同一段紧跟有效内联引用放行" w_link_ref_after
positive linktextref "可见链接文字中的内联源码引用放行" w_link_text_ref
positive htmlunclosedinline "段落中未闭合 <!-- 后的内联源码引用放行" w_html_unclosed_comment_inline
positive htmlshortcomment "段落中短注释 <!--> 后的内联源码引用放行" w_html_short_comment
positive htmlshort3comment "段落中短注释 <!---> 后的内联源码引用放行" w_html_short3_comment
positive htmltype7blank "type 7 HTML 块遇空行闭合后正文源码引用放行" w_html_type7_blank
positive htmldecllowerclosed "块级小写声明当行闭合后正文源码引用放行" w_html_decl_lower_closed
positive cjk1000notdef "超过 999 个汉字的链接标签不是定义，其目的地反引号引用放行" w_cjk_1000_notdef
positive greekfullref "Unicode 大小写折叠（Σ vs σ）匹配完整引用使外层失活，引用放行" w_greek_casefold_fullref
positive atxnorefdef "ATX 标题中形如 [demo]: 的内容不作引用定义，保留内联代码引用放行" w_atx_no_refdef
positive setextafterdef "Setext 标题前合法链接引用定义后有效引用放行" w_setext_after_def
positive nbspmatch "两端同样含 U+00A0 的标签互相匹配使外层失活，引用放行" w_nbsp_same_match
positive asciispacematch "标签首尾 ASCII 空格归一化匹配使外层失活，引用放行" w_ascii_space_match
positive tailfailshortcut "行内链接尾解析失败后回退到已定义简写引用使外层失活，引用放行" w_inline_tail_fail_shortcut
positive nestedshortcut "已定义内层简写引用 [inner] 使外层方括号失活，尾随引用放行" w_nested_shortcut_link
positive nestedcollapsed "已定义内层折叠引用 [inner][] 使外层方括号失活，尾随引用放行" w_nested_collapsed_link
positive fullrefundef "未定义完整引用标签内的反引号保留内联代码跨度并放行" w_fullref_undef_span

echo "== 场景 3: Markdown 源码引用反例（每例只改一个条件）=="
negative n-bare "同一引用在另一行不在反引号内出现，仍拦截" host:port blob w_bare
negative n-missing "目标文件不在所属提交的树里，拦截" host:port blob w_missing
negative n-unclosed "缺闭合反引号，拦截" host:port blob w_unclosed
negative n-escaped "反引号被反斜杠转义，不算代码引用，拦截" host:port blob w_escaped
negative n-oddbs2 "第二行开反引号前奇数个反斜杠（\\\`）不算代码引用，拦截" host:port blob w_odd_bs_line2
negative n-oddtick "前面的反引号只是别的跨度的闭合串，引用不在代码跨度里，拦截" host:port blob w_oddtick
negative n-nestedtick "外层更长反引号把内层反引号变成字面文本，不放行，拦截" host:port blob w_nested_tick
negative n-fenced "围栏代码块里的反引号不按内联源码引用放行，拦截" host:port blob w_fenced_md
negative n-indented "4 空格缩进代码块里的反引号不按内联源码引用放行，拦截" host:port blob w_indented_code
negative n-list5sp "列表标记后 5 个空格构成缩进代码块，不按行内引用放行，拦截" host:port blob w_list_5spaces
negative n-listfenced "列表项内反引号围栏代码块里的反引号不按内联源码引用放行，拦截" host:port blob w_list_fenced
negative n-listfenced-tilde "列表项内波浪线围栏代码块里的反引号不按内联源码引用放行，拦截" host:port blob w_list_fenced_tilde
negative n-nestedlist-tilde "两层列表内波浪线围栏代码块里的反引号不放行，拦截" host:port blob w_nested_list_tilde
negative n-listbq-tilde "列表内引用块里的波浪线围栏里的反引号不放行，拦截" host:port blob w_list_bq_tilde
negative n-nestedbq-tilde "两层引用块内波浪线围栏里的反引号不放行，拦截" host:port blob w_nested_bq_tilde
negative n-topfence-bq "顶层围栏中字面引用符后接围栏符不提前关闭顶层围栏，拦截" host:port blob w_top_fence_lit_bq
negative n-htmlblk "HTML 注释块内的反引号不按内联源码引用放行，拦截" host:port blob w_html_comment_block
negative n-htmlinline "行内 HTML 注释内的反引号不按内联源码引用放行，拦截" host:port blob w_html_comment_inline
negative n-htmldiv "<div> HTML 块内的反引号不按内联源码引用放行，拦截" host:port blob w_html_div
negative n-htmlpi "HTML 处理指令内的反引号不按内联源码引用放行，拦截" host:port blob w_html_pi
negative n-htmlcdata "CDATA 节内的反引号不按内联源码引用放行，拦截" host:port blob w_html_cdata
negative n-htmlattr "行内 HTML 属性里的反引号不按内联源码引用放行，拦截" host:port blob w_html_inline_attr
negative n-para2dot "段落中以 2. 开始的续行不切断前段反引号配对，拦截" host:port blob w_para_2dot_cont
negative n-bqlazysetext "引用块惰性续行 === 不构成 Setext 标题，前段未闭合反引号继续影响下段，拦截" host:port blob w_bq_lazy_setext_unclosed
negative n-linkrefdef "链接引用定义目的地里的反引号不按内联引用放行，拦截" host:port blob w_link_ref_def
negative n-linkrefdefbqtitle "引用块容器内多行链接引用定义标题里的反引号不放行，拦截" host:port blob w_link_ref_def_bq_title
negative n-inlinelinkdest "行内链接目的地里的反引号不按内联引用放行，拦截" host:port blob w_inline_link_dest
negative n-validinlinewins "存在同名简写定义时有效行内链接仍优先并拦截目的地引用" host:port blob w_valid_inline_wins
negative n-inlinelinktitle "行内链接标题里的反引号不按内联引用放行，拦截" host:port blob w_inline_link_title
negative n-inlineimgdest "行内图片目的地里的反引号不按内联引用放行，拦截" host:port blob w_inline_img_dest
negative n-inlineimgtitle "行内图片标题里的反引号不按内联引用放行，拦截" host:port blob w_inline_img_title
negative n-thematicstar "优先级高于列表的 * * * 后接缩进代码，拦截" host:port blob w_thematic_star_indented
negative n-thematicdashbq "引用块内 - - - 后接缩进代码，拦截" host:port blob w_thematic_dash_bq_indented
negative n-bqlazybadfence "引用块惰性续行含反引号 info 的无效围栏保持前段语义，拦截" host:port blob w_bq_lazy_invalid_fence
negative n-htmlpreblank "type 1 <pre> 块跨空行仍覆盖后续引用，拦截" host:port blob w_html_pre_blank
negative n-htmldecllowblk "块级小写声明 <!doctype> 块内的引用，拦截" host:port blob w_html_decl_lower_blk
negative n-htmldecllowinl "行内小写声明 <!doctype ...> 内的引用，拦截" host:port blob w_html_decl_lower_inline
negative n-htmltype7before "type 7 HTML 块遇空行闭合前的引用被拦截" host:port blob w_html_type7_before_blank
negative n-cjk999def "恰好 999 个汉字的链接引用定义目的地里的引用被拦截" host:port blob w_cjk_999_def
negative n-atxnoregister "ATX 标题不登记引用标签，后续外层链接保持活性并跳过目的地引用，拦截" host:port blob w_atx_no_register_outer
negative n-nestedimgactive "内层图片引用不使外层链接失活，外层目的地引用被跳过并拦截" host:port blob w_nested_img_active
negative n-nbspmismatch "标签首尾 U+00A0 不被 CommonMark strip() 剥除，外层保持活性并拦截" host:port blob w_nbsp_mismatch
negative n-undefblocks "语法有效但未定义的完整引用标签阻止回退简写引用，外层保持活性并拦截" host:port blob w_fullref_undef_blocks_shortcut
negative n-blanksplit "跨空行的未闭合反引号不构成代码跨度，拦截" host:port blob w_blank_split
negative n-line2url "第二行反引号内的带协议路径同样拦截（防偏移误加）" host:port blob w_line2_url
negative n-line2hosturl "第二行反引号内的真实 URL 拦截且不截掉前缀" host:port blob w_line2_host_url "$HP"
negative n-samelineurl "同一行含合法反引号引用与同值 URL，URL 仍拦截" host:port blob w_sameline_url
negative n-mdsymlink "Markdown 路径本身是符号链接而非普通文件，拦截" host:port blob w_md_symlink
negative n-scheme "引用带协议，拦截" host:port blob w_scheme
negative n-userinfo "引用带用户信息，拦截" host:port blob w_userinfo
negative n-proto "协议相对地址（双斜线开头），拦截" host:port blob w_proto
negative n-query "行号后面带查询串，拦截" host:port blob w_query
negative n-parent "路径含父目录段，拦截" host:port blob w_parent
negative n-abs "绝对路径，拦截" host:port blob w_abs
negative n-root "根目录文件没写显式点斜线（新后缀），拦截" host:port blob w_root
negative n-case "大小写与受跟踪路径不一致，拦截" host:port blob w_case
negative n-symlink "目标是软链接而不是普通文件，拦截" host:port blob w_symlink
negative n-dir "目标是目录而不是普通文件，拦截" host:port blob w_dir
negative n-notmd "同样的引用写在非 Markdown 文件里，拦截" host:port blob w_notmd
negative n-ipv4 "IPv4 字面量不是源码引用，拦截" host:port blob w_ipv4 "$IP4"
negative n-ipv6 "IPv6 字面量不是源码引用，拦截" host:port blob w_ipv6 "$IP6"
negative n-sameline "同一行有合法引用也有裸的敏感地址，地址仍拦截" host:port blob w_sameline "$HP"

echo "== 场景 4: 同一 blob 多路径、多根对象、兄弟子树、工作区与精确指纹 =="
build shared w_shared
check "准备：Markdown 与非 Markdown 两个路径确实共用同一个 blob" same_blob README.md NOTES.txt
scan "$SCAN" "$(rev "$R")"
check "共用 blob：非 Markdown 路径上的引用被拦" hit host:port blob
positive shared-md "共用 blob 只出现在两个 Markdown 路径时放行" w_shared_md
build worktree w_with_ref_only
put "$R/docs/tool${DOT}py" '# untracked' $'\n'
scan "$SCAN" "$(rev "$R")"
check "目标只存在于工作区、不在提交树里，拦截（不看工作区）" hit host:port blob
build oldroot w_with_ref_only
OLD_ROOT=$(rev "$R")
git -C "$R" checkout -q --orphan main2
git -C "$R" rm -rfq .
with_tool; with_ref; commit "$R" independent-valid
NEW_ROOT=$(rev "$R")
scan "$SCAN" "$OLD_ROOT"
check "多根对象：只扫旧根（它的树里还没有目标文件）时引用被拦" hit host:port blob
scan "$SCAN" "$NEW_ROOT"
check "多根对象：独立新根的每棵可达树都有目标文件，只扫新根时放行" ok_pass
scan "$SCAN" "$OLD_ROOT" "$NEW_ROOT"
check "多根对象：新旧根一起扫描，旧根缺失目标时仍拦截（不能跨根洗白）" hit host:port blob
git -C "$R" branch side "$OLD_ROOT"
scan "$SCAN" "$(rev "$R" side)"
check "旁支自有历史里没有目标文件：单独扫描旁支时被拦" hit host:port blob
scan "$SCAN" "$(rev "$R" side)" "$NEW_ROOT"
check "旁支与独立主线一起扫描：旁支树缺失目标时仍拦截" hit host:port blob

R=$TMP/sibling-subtrees; newrepo "$R"
put "$R/a/ref.md" "$(mdref "$REF")" $'\n'
put "$R/b/ref2.md" "$(mdref "$(ref "docs/other${DOT}py" 2)")" $'\n'
with_tool
put "$R/docs/other${DOT}py" '# other' $'\n'
commit "$R" valid-root
VALID_ROOT=$(rev "$R")
git -C "$R" rm -q "docs/other${DOT}py"
commit "$R" dropped-other
DROPPED_ROOT=$(rev "$R")
R_SIB=$TMP/sibling-both; newrepo "$R_SIB"
put "$R_SIB/a/ref.md" "$(mdref "$REF")" $'\n'
put "$R_SIB/b/ref2.md" "$(mdref "$(ref "docs/other${DOT}py" 2)")" $'\n'
put "$R_SIB/docs/tool${DOT}py" '# tool' $'\n'
put "$R_SIB/docs/other${DOT}py" '# other' $'\n'
commit "$R_SIB" base-both
SIB_1=$(rev "$R_SIB")
put "$R_SIB/docs/extra.txt" 'v2' $'\n'
commit "$R_SIB" next-both
SIB_2=$(rev "$R_SIB")
seed_ok=true
for seed in 0 1 2 3 7 42; do
  (cd "$R_SIB" && env -u ALPHAGPS_FINGERPRINTS_FILE PYTHONHASHSEED="$seed" python3 -B "$SCAN" "$SIB_1" "$SIB_2" >/dev/null 2>&1) || seed_ok=false
  (cd "$R_SIB" && env -u ALPHAGPS_FINGERPRINTS_FILE PYTHONHASHSEED="$seed" python3 -B "$SCAN" "$SIB_2" "$SIB_1" >/dev/null 2>&1) || seed_ok=false
done
check "兄弟子树跨根共享且各根均有目标：多种 PYTHONHASHSEED 与逆序根均放行" test "$seed_ok" = true
R=$TMP/sibling-subtrees
DROPPED_BLOB=$(git -C "$R" rev-parse "$DROPPED_ROOT:b/ref2.md")
seed_fail=true
for seed in 0 1 2 3 4 5 6 7 42 99; do
  (cd "$R" && env -u ALPHAGPS_FINGERPRINTS_FILE PYTHONHASHSEED="$seed" python3 -B "$SCAN" "$VALID_ROOT" "$DROPPED_ROOT" > "$OUT" 2>&1)
  rc1=$?
  [ "$rc1" -eq 1 ] && has "host:port 命中 (blob $DROPPED_BLOB)" || seed_fail=false
  (cd "$R" && env -u ALPHAGPS_FINGERPRINTS_FILE PYTHONHASHSEED="$seed" python3 -B "$SCAN" "$DROPPED_ROOT" "$VALID_ROOT" > "$OUT" 2>&1)
  rc2=$?
  [ "$rc2" -eq 1 ] && has "host:port 命中 (blob $DROPPED_BLOB)" || seed_fail=false
done
check "兄弟子树缺失目标于其一：多种 PYTHONHASHSEED 与逆序根均退出 1 并按 host:port 拦截缺失目标文档 blob" test "$seed_fail" = true
FPX=$TMP/fingerprints.txt
build exact w_legal
fpfile "docs/tool${DOT}py"
scan "$SCAN" --fp "$FPX" "$(rev "$R")"
check "精确指纹恰好是合法源码引用的路径：通用规则放行，精确指纹仍拦截" hit 配置指纹 blob
build pathfp w_pathfp
fpfile "$PATH_FP"
scan "$SCAN" --fp "$FPX" "$(rev "$R")"
check "精确指纹出现在文件路径里，拦截" hit 配置指纹 tree

echo "== 场景 5: 祖先命中、注解 tag 消息、提交信息与文件名 =="
R=$TMP/ancestor; newrepo "$R"
put "$R/old.txt" "${PEM_HEAD}RSA ${PEM_PLAIN}" $'\n'; commit "$R" add
rm "$R/old.txt"; commit "$R" remove
check "准备：HEAD 的树里已经没有命中文件" test ! -e "$R/old.txt"
scan "$SCAN" "$(rev "$R")"
check "祖先提交里有私钥头、HEAD 已删除，仍然拦截" hit private-key blob
check "祖先命中：输出不回显私钥头" lacks "${PEM_HEAD}RSA ${PEM_PLAIN}"
build tagmsg w_plain
git -C "$R" -c user.name=fixture -c user.email=fixture@repo tag -a -m "artifact=/home/${TAG_USER}/config" v9 HEAD
TAG_OID=$(rev "$R" v9)
scan "$SCAN" "$(rev "$R")"
check "注解 tag 不在根对象的可达范围内时不扫描它" ok_pass
scan "$SCAN" "$TAG_OID"
check "注解 tag 消息里有本机路径，拦截" hit home tag
R=$TMP/commitmsg; newrepo "$R"; put "$R/README.md" 'plain readme' $'\n'
commit "$R" "contact: ${MAIL}"
scan "$SCAN" "$(rev "$R")"
check "提交信息里有私有邮箱，拦截" hit email commit
check "提交信息命中：输出不回显邮箱" lacks "$MAIL"
R=$TMP/filename; newrepo "$R"
put "$R/docs/${MAIL}.txt" 'plain' $'\n'; commit "$R" add
scan "$SCAN" "$(rev "$R")"
check "文件名里有私有邮箱，拦截" hit email tree
check "文件名命中：输出不回显邮箱" lacks "$MAIL"
negative n-home "文件内容里有本机路径（不是占位符），拦截" home blob w_home "/home/${TAG_USER}"

echo "== 场景 6: 私钥头与固定格式 token（拼接的假值，输出不回显）=="
negative n-pem-plain "私钥头（无算法前缀），拦截" private-key blob w_pem_plain "${PEM_HEAD}${PEM_PLAIN}"
negative n-pem-rsa "RSA 私钥头，拦截" private-key blob w_pem_rsa "${PEM_HEAD}RSA ${PEM_PLAIN}"
negative n-pem-ssh "OpenSSH 私钥头，拦截" private-key blob w_pem_ssh "${PEM_HEAD}OPENSSH ${PEM_PLAIN}"
negative n-pem-enc "加密私钥头，拦截" private-key blob w_pem_enc "${PEM_HEAD}ENCRYPTED ${PEM_PLAIN}"
negative n-pem-ec "EC 私钥头，拦截" private-key blob w_pem_ec "${PEM_HEAD}EC ${PEM_PLAIN}"
negative n-pem-pgp "PGP 私钥块头，拦截" private-key blob w_pem_pgp "${PEM_HEAD}PGP ${PEM_PLAIN%-----} BLOCK-----"
positive p-pem-split "私钥头拆在两行，不构成完整私钥头，放行" w_pem_split
positive p-pubkey "公钥头与证书头不是私钥头，放行" w_pubkey
TOKEN_RULES=(github-token github-installation-token github-fine-grained-token gitlab-token aws-access-key-id google-api-key stripe-live-key npm-token sendgrid-key openai-key)
TOKEN_VALUES=("$T_GITHUB" "$T_GITHUB_INST" "$T_GITHUB_FINE" "$T_GITLAB" "$T_AWS" "$T_GOOGLE" "$T_STRIPE" "$T_NPM" "$T_SENDGRID" "$T_OPENAI")
TOKEN_WRITERS=(w_github w_github_inst w_github_fine w_gitlab w_aws w_google w_stripe w_npm w_sendgrid w_openai)
for i in "${!TOKEN_RULES[@]}"; do
  negative "tok-$i" "固定前缀与结构的 token（${TOKEN_RULES[$i]}）被拦截" "${TOKEN_RULES[$i]}" blob "${TOKEN_WRITERS[$i]}" "${TOKEN_VALUES[$i]}"
done
negative tok-oa-proj "OpenAI 项目 key（sk-proj-）被拦截" openai-key blob w_openai_proj "$T_OPENAI_PROJ"
negative tok-oa-svc "OpenAI 服务账号 key（sk-svcacct-）被拦截" openai-key blob w_openai_svc "$T_OPENAI_SVC"
negative tok-oa-admin "OpenAI 管理 key（sk-admin-）被拦截" openai-key blob w_openai_admin "$T_OPENAI_ADMIN"
negative tok-gh-legacy-inst "GitHub 传统安装 token（ghs_36）被拦截" github-token blob w_github_legacy_inst "$T_GITHUB_LEGACY_INST"
positive p-openai-nonkey "普通长连字符测试标识（不含 T3BlbkFJ）不误报，放行" w_openai_nonkey_long
positive p-token-boundary "token 前面紧贴字母数字时不匹配，放行" w_token_boundary
positive p-token-boundary-inst "ghs_ 安装 token（新版与传统）前贴字母不匹配，放行" w_token_boundary_inst
positive p-token-boundary-oa "OpenAI 新格式前缀紧贴字母或连字符不匹配，放行" w_token_boundary_openai
positive p-token-short "前缀后面的长度不够时不匹配，放行" w_token_short

echo "== 场景 7: 指纹文件加载（默认路径、环境变量覆盖与坏配置）=="
DEFAULT_FP=${SCAN%/*}/release.fingerprints
printf 'FINGERPRINT=%s\n' "$FP_PRODUCT" > "$DEFAULT_FP"
build fp-clean w_plain
scan "$SCAN" "$(rev "$R")"
check "有指纹文件而仓库干净时通过" ok_pass
check "默认路径有指纹文件：覆盖范围行标明已加载" has '通用模式 + 本机配置指纹'
build fp-hit w_fp_product
scan "$SCAN" "$(rev "$R")"
check "默认路径的指纹在历史对象里命中，拦截" hit 配置指纹 blob
check "指纹命中：输出不回显指纹值" lacks "$FP_PRODUCT"
fpfile "$FP_PRODUCT"
scan "$SCAN" --fp "$FPX" "$(rev "$R")"
check "环境变量指定同一份指纹：同样拦截" hit 配置指纹 blob
fpfile "$FP_OTHER"
scan "$SCAN" --fp "$FPX" "$(rev "$R")"
check "环境变量指定其它文件时不加载默认路径的指纹" ok_pass
build fp-other w_fp_other
scan "$SCAN" --fp "$FPX" "$(rev "$R")"
check "环境变量指定文件里的指纹命中，拦截" hit 配置指纹 blob
rm -- "$DEFAULT_FP"
# bad_config <名称> <说明> <预期文字> <写入函数>：坏配置写入 FPX，扫描干净仓库必须拒绝运行。
bad_config() {
  local name=$1 desc=$2 expected=$3 writer=$4
  rm -rf -- "$FPX"
  "$writer"
  R=$TMP/clean
  scan "$SCAN" --fp "$FPX" "$CLEAN"
  check "$desc" refused "$expected"
}
bad_config c-empty "空文件：拒绝运行" '指纹配置没有有效值' cfg_empty
bad_config c-comment "只有空行和注释：拒绝运行" '指纹配置没有有效值' cfg_comment
bad_config c-cr "含 CR：拒绝运行" '指纹配置含 CR 或 NUL' cfg_cr
bad_config c-nul "含 NUL：拒绝运行" '指纹配置含 CR 或 NUL' cfg_nul
bad_config c-key "键名不是 FINGERPRINT：报出第 1 行" '指纹配置第 1 行格式非法或值重复' cfg_key
bad_config c-trailing "值尾有空格：报出第 2 行" '指纹配置第 2 行格式非法或值重复' cfg_trailing
bad_config c-leading "值首有空格：报出第 1 行" '指纹配置第 1 行格式非法或值重复' cfg_leading
bad_config c-quotes "值带引号：报出第 1 行" '指纹配置第 1 行格式非法或值重复' cfg_quotes
bad_config c-backslash "值带反斜杠：报出第 1 行" '指纹配置第 1 行格式非法或值重复' cfg_backslash
bad_config c-backtick "值带反引号：报出第 1 行" '指纹配置第 1 行格式非法或值重复' cfg_backtick
bad_config c-dollar "值带美元符：报出第 1 行" '指纹配置第 1 行格式非法或值重复' cfg_dollar
bad_config c-control "值含控制字符：报出第 1 行" '指纹配置第 1 行格式非法或值重复' cfg_control
bad_config c-dup "大小写不同的重复值：报出第 2 行" '指纹配置第 2 行格式非法或值重复' cfg_dup
bad_config c-missing "环境变量指向不存在的文件：拒绝运行" '指纹配置不存在' cfg_missing
bad_config c-dir "环境变量指向目录：拒绝运行" '指纹配置须为普通文件' cfg_dir
bad_config c-dangling "环境变量指向悬空软链接：拒绝运行" '指纹配置不存在' cfg_dangling
bad_config c-nonutf8 "不是 UTF-8：拒绝运行" '指纹配置须使用 UTF-8' cfg_nonutf8
R=$TMP/clean
scan "$SCAN" --fp "" "$CLEAN"
check "环境变量为空字符串：拒绝运行" refused 'ALPHAGPS_FINGERPRINTS_FILE 为空'
ln -s "$TMP/nowhere" "$DEFAULT_FP"
scan "$SCAN" "$CLEAN"
check "默认路径是悬空软链接：拒绝运行" refused '指纹配置不存在'
rm -- "$DEFAULT_FP"
printf 'FINGERPRINT=%s\n' "$FP_PRODUCT" > "$TMP/real-fingerprints"
rm -f -- "$FPX"
ln -s "$TMP/real-fingerprints" "$FPX"
build fp-link w_fp_product
scan "$SCAN" --fp "$FPX" "$(rev "$R")"
check "环境变量指向普通文件的软链接：按目标内容加载并拦截" hit 配置指纹 blob
if [[ $(id -u) -ne 0 ]]; then
  printf 'FINGERPRINT=%s\n' "$FP_PRODUCT" > "$FPX"; chmod 000 "$FPX"
  R=$TMP/clean
  scan "$SCAN" --fp "$FPX" "$CLEAN"
  check "指纹文件不可读：拒绝运行" refused '指纹配置不可读'
  chmod 600 "$FPX"; rm -f -- "$FPX"
fi

echo "== 场景 8: 浅克隆 =="
build deep w_plain
git clone -q --depth 1 "file://$R" "$TMP/shallow"
R=$TMP/shallow
scan "$SCAN" "$(rev "$R")"
check "浅克隆无法覆盖全部可达历史：拒绝运行" refused '浅克隆无法扫描全部可达历史'

echo "== 场景 9: 扫描器变异验证（对应的正反例必须识破削弱）=="
# mutate <副本> <旧串> <新串>：旧串在扫描器里必须恰好出现一次。
mutate() {
  python3 -B - "$SCAN" "$1" "$2" "$3" <<'PY'
import sys
src, dst, old, new = sys.argv[1:5]
text = open(src, encoding="utf-8").read()
if text.count(old) != 1:
    sys.exit(f"变异点出现 {text.count(old)} 次，应恰好 1 次：{old!r}")
open(dst, "w", encoding="utf-8").write(text.replace(old, new))
PY
}
# drop_rule <副本> <类别>：删掉 GENERIC 里该类别的一条规则。
drop_rule() {
  python3 -B - "$SCAN" "$1" "$2" <<'PY'
import sys
src, dst, category = sys.argv[1:4]
text = open(src, encoding="utf-8").read()
start = text.index(f'    "{category}": re.compile(')
depth = 0
position = start
while True:
    char = text[position]
    if char == "(":
        depth += 1
    elif char == ")":
        depth -= 1
        if depth == 0:
            break
    position += 1
end = text.index("\n", position)
open(dst, "w", encoding="utf-8").write(text[:start] + text[end + 1:])
PY
}
# weak <编号> <旧串> <新串>：生成变异副本，路径存入 WEAK。
weak() {
  WEAK=$TMP/weak-$1/release_fingerprint_scan.py
  mkdir -p "${WEAK%/*}"
  mutate "$WEAK" "$2" "$3"
}
build m-missing w_missing
M_ROOT=$(rev "$R")
weak suffix 'b".kt", b".md", b".xml", b".properties")' 'b".kt", b".md", b".xml", b".properties", b".py")'
check "准备：变异副本已生成（新后缀进裸后缀表）" test -s "$WEAK"
scan "$SCAN" "$M_ROOT"; check "强扫描器：目标不在树里的 .py 引用被拦" hit host:port blob
scan "$WEAK" "$M_ROOT"; check "变异（新后缀进裸后缀表）：该反例识破削弱" ok_pass
weak untracked '    return cache[key]' '    return True or cache[key]'
check "准备：变异副本已生成（不再核对树内文件）" test -s "$WEAK"
scan "$WEAK" "$M_ROOT"; check "变异（不核对树内文件）：该反例识破削弱" ok_pass
build m-nested w_nested_tick
M_ROOT=$(rev "$R")
weak nested '    span_start = spans.get(end)
    if span_start is None or span_start > start:
        return None' '    span_start = data.rfind(b"`", 0, start) + 1
    if span_start <= 0 or data[end:end + 1] != b"`":
        return None'
check "准备：变异副本已生成（不检查完整代码跨度）" test -s "$WEAK"
scan "$SCAN" "$M_ROOT"; check "强扫描器：外层更长反引号裹住的引号不被放行" hit host:port blob
scan "$WEAK" "$M_ROOT"; check "变异（不检查完整代码跨度）：被外层双反引号嵌套反例识破" ok_pass

build m-oddtick w_oddtick
M_ROOT=$(rev "$R")
python3 -B - "$SCAN" "$TMP/weak-naive/release_fingerprint_scan.py" <<'PY'
import pathlib, sys
src, dst = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
dst.parent.mkdir(parents=True, exist_ok=True)
text = src.read_text("utf-8")
old = "    span_start = spans.get(end)\n    if span_start is None or span_start > start:\n        return None"
new = "    span_start = data.rfind(b'`', 0, start) + 1\n    if span_start <= 0 or data[end:end + 1] != b'`':\n        return None"
assert old in text
dst.write_text(text.replace(old, new, 1), "utf-8")
PY
scan "$SCAN" "$M_ROOT"; check "强扫描器：不在独立代码跨度里的引用被拦" hit host:port blob
scan "$TMP/weak-naive/release_fingerprint_scan.py" "$M_ROOT"; check "变异（只看前后紧邻反引号、不配对跨度）：被奇数反引号反例识破" ok_pass
build m-nested-ref w_nested_tick
scan "$TMP/weak-naive/release_fingerprint_scan.py" "$(rev "$R")"; check "变异（不配对跨度）：被外层双反引号嵌套反例识破" ok_pass
build m-fenced-ref w_fenced_md
scan "$TMP/weak-naive/release_fingerprint_scan.py" "$(rev "$R")"; check "变异（不配对跨度）：被围栏代码块反例识破" ok_pass

build m-shared w_shared
M_ROOT=$(rev "$R")
weak anypath 'is_regular_md = mode in (b"100644", b"100755") and path.endswith(b".md")' 'is_regular_md = True'
check "准备：变异副本已生成（任意路径及模式都按普通 Markdown 处理）" test -s "$WEAK"
scan "$SCAN" "$M_ROOT"; check "强扫描器：共用 blob 在非 Markdown 路径被拦" hit host:port blob
scan "$WEAK" "$M_ROOT"; check "变异（任意路径都按 Markdown 处理）：被共用路径反例识破" ok_pass
build m-mdsymlink w_md_symlink
scan "$SCAN" "$(rev "$R")"; check "强扫描器：Markdown 路径是符号链接时被拦" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（不查 100644/100755 模式）：被 .md 符号链接反例识破" ok_pass

build m-exact w_legal
M_ROOT=$(rev "$R")
fpfile "docs/tool${DOT}py:3"   # 指纹带行号：只出现在对象内容里，不会同时落在文件路径上
weak exact 'if any(value in lowered for value in fingerprints):
                    findings.add((oid, kind, "配置指纹"))' 'if False and any(value in lowered for value in fingerprints):
                    findings.add((oid, kind, "配置指纹"))'
check "准备：变异副本已生成（跳过对象内容的精确指纹）" test -s "$WEAK"
scan "$SCAN" --fp "$FPX" "$M_ROOT"; check "强扫描器：精确指纹命中合法源码引用（对象内容）被拦" hit 配置指纹 blob
scan "$WEAK" --fp "$FPX" "$M_ROOT"; check "变异（跳过对象内容的精确指纹）：该反例识破削弱" ok_pass
build m-pathfp w_pathfp
M_ROOT=$(rev "$R")
fpfile "$PATH_FP"
weak pathtext 'findings.add((oid, b"tree", "配置指纹"))' 'pass'
check "准备：变异副本已生成（跳过文件路径的精确指纹）" test -s "$WEAK"
scan "$SCAN" --fp "$FPX" "$M_ROOT"; check "强扫描器：文件路径里的精确指纹被拦" hit 配置指纹 tree
scan "$WEAK" --fp "$FPX" "$M_ROOT"; check "变异（跳过文件路径的精确指纹）：该反例识破削弱" ok_pass

weak noperroot 'if not is_regular_md or not tracked_file(trees, root, reference, tracked):' 'if not is_regular_md:'
check "准备：变异副本已生成（不在该版本树核对目标）" test -s "$WEAK"
build m-missing2 w_missing
M_ROOT=$(rev "$R")
scan "$SCAN" "$M_ROOT"; check "强扫描器：目标不在所属提交树里的引用被拦" hit host:port blob
scan "$WEAK" "$M_ROOT"; check "变异（不核对所属版本树）：该反例识破削弱" ok_pass

python3 -B - "$SCAN" "$TMP/weak-shortcircuit/release_fingerprint_scan.py" <<'PY'
import pathlib, sys
src, dst = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
dst.parent.mkdir(parents=True, exist_ok=True)
text = src.read_text("utf-8")
old_holds = """            if oid not in holds:
                has_ref = False
                for mode, _, child in trees[oid]:
                    if mode == b"40000":
                        if holds_reference(child):
                            has_ref = True
                    elif child in reference_blobs:
                        has_ref = True
                holds[oid] = has_ref"""
new_holds = """            if oid not in holds:
                holds[oid] = False
                holds[oid] = any(
                    holds_reference(child) if mode == b"40000" else child in reference_blobs
                    for mode, _, child in trees[oid]
                )"""
assert old_holds in text and "sorted(root_trees)" in text
text = text.replace(old_holds, new_holds, 1).replace("sorted(root_trees)", "root_trees")
dst.write_text(text, "utf-8")
PY
WEAK="$TMP/weak-shortcircuit/release_fingerprint_scan.py"
check "准备：变异副本已生成（holds_reference 短路 + 未排序 root_trees）" test -s "$WEAK"
sib_escaped=0
for seed in 0 1 2 3 4 5 6 7 42 99; do
  (cd "$TMP/sibling-subtrees" && env -u ALPHAGPS_FINGERPRINTS_FILE PYTHONHASHSEED="$seed" python3 -B "$WEAK" "$VALID_ROOT" "$DROPPED_ROOT" >/dev/null 2>&1) && sib_escaped=1
done
check "变异（holds_reference 短路）：被兄弟子树跨根测试在哈希种子扰动下误放行识破" test "$sib_escaped" -eq 1
build m-boundary w_token_boundary
M_ROOT=$(rev "$R")
weak boundary 'if category in TOKEN_PRECEDING and match.start() and data[match.start() - 1:match.start()] in TOKEN_PRECEDING[category]:' 'if False and category in TOKEN_PRECEDING:'
check "准备：变异副本已生成（去掉 token 的起始边界）" test -s "$WEAK"
scan "$SCAN" "$M_ROOT"; check "强扫描器：token 前面紧贴字母数字时不匹配" ok_pass
scan "$WEAK" "$M_ROOT"; check "变异（去掉 token 的起始边界）：该正例识破削弱" hit github-token blob
for i in "${!TOKEN_RULES[@]}"; do
  build "m-tok-$i" "${TOKEN_WRITERS[$i]}"
  M_ROOT=$(rev "$R")
  drop_rule "$TMP/weak-rule.py" "${TOKEN_RULES[$i]}"
  check "准备：变异副本已生成（删掉 ${TOKEN_RULES[$i]} 规则）" test -s "$TMP/weak-rule.py"
  scan "$SCAN" "$M_ROOT"; check "强扫描器：${TOKEN_RULES[$i]} 被拦截" hit "${TOKEN_RULES[$i]}" blob
  scan "$TMP/weak-rule.py" "$M_ROOT"; check "变异（删掉 ${TOKEN_RULES[$i]} 规则）：该反例识破削弱" ok_pass
done
build m-tok-oaproj w_openai_proj
drop_rule "$TMP/weak-rule.py" openai-key
scan "$SCAN" "$(rev "$R")"; check "强扫描器：openai-key（sk-proj-）被拦截" hit openai-key blob
scan "$TMP/weak-rule.py" "$(rev "$R")"; check "变异（删掉 openai-key 规则）：被 sk-proj- 反例识破" ok_pass
build m-tok-oasvc w_openai_svc
scan "$SCAN" "$(rev "$R")"; check "强扫描器：openai-key（sk-svcacct-）被拦截" hit openai-key blob
scan "$TMP/weak-rule.py" "$(rev "$R")"; check "变异（删掉 openai-key 规则）：被 sk-svcacct- 反例识破" ok_pass

build m-oaadmin w_openai_admin
weak oaadmin 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{20,})"' 'rb"(?:proj|svcacct)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{20,})"'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：sk-admin- key 被拦截" hit openai-key blob
scan "$WEAK" "$(rev "$R")"; check "变异（删掉 admin 分支）：被 sk-admin- 独立回归识破" ok_pass

build m-ghleginst w_github_legacy_inst
weak ghleginst 'rb"gh[pousr]_[A-Za-z0-9]{36}"' 'rb"gh[pour]_[A-Za-z0-9]{36}"'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：传统 ghs_ 安装 token 被拦截" hit github-token blob
scan "$WEAK" "$(rev "$R")"; check "变异（传统 github-token 删掉 s 分支）：被 ghs_36 独立回归识破" ok_pass

build m-oneline w_atx_after_unclosed
weak oneline 'for line in data.splitlines(keepends=True):' 'for line in [data]:'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：前段未闭合反引号接 ATX 标题时标题内有效引用放行" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（禁用按行分段）：被前段未闭合反引号与 ATX 标题跨块隔离回归识破" hit host:port blob

build m-nofence w_list_fenced_tilde
weak nofence 'if fm := _match_valid_fence_open(tail):' 'if False and (fm := _match_valid_fence_open(tail)):'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：列表项内波浪线围栏代码块里的引用被拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（禁用围栏识别）：被列表内围栏回归识破" ok_pass

build m-norawhtml w_html_pre_blank
weak norawhtml 'if HTML_OPEN_RAW_RE.match(tail):' 'if False and HTML_OPEN_RAW_RE.match(tail):'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：type 1 <pre> 跨空行仍覆盖引用并拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（仅禁用 type 1 <pre> 原始文本块）：被跨空行 <pre> 回归识破" ok_pass

build m-nolinkref w_link_ref_def
weak nolinkref 'while (ref_def := _match_link_ref_def(buf, trim)) is not None:' 'while False and (ref_def := _match_link_ref_def(buf, trim)) is not None:'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：链接引用定义目的地里的引用被拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（禁用链接引用定义识别）：被链接引用定义回归识破" ok_pass

build m-nolinktail w_inline_link_dest
weak nolinktail 'matched_end = _parse_inline_link_tail(buf, index + 1)' 'matched_end = None'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：行内链接目的地里的引用被拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（禁用行内链接尾解析）：被行内链接目的地回归识破" ok_pass

build m-noquote w_nested_bq_tilde
weak noquote 'def _match_blockquote(cur):' 'def _match_blockquote(cur):
    return False'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：两层引用块内波浪线围栏里的引用被拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（去掉引用块处理）：被两层引用块波浪线围栏回归识破" ok_pass

build m-nohtml w_html_div
weak nohtml 'def _html_stop_condition(tail, in_paragraph):' 'def _html_stop_condition(tail, in_paragraph):
    return None'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：<div> HTML 块里的引用被拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（去掉原始 HTML 块处理）：被 <div> HTML 块回归识破" ok_pass

build m-notype7 w_html_type7_before_blank
weak notype7 'if not in_paragraph and HTML_TYPE7_RE.match(tail):' 'if False and not in_paragraph and HTML_TYPE7_RE.match(tail):'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：type 7 HTML 块闭合前的引用被拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（禁用 type 7 HTML 块识别）：被 type 7 空行前回归识破" ok_pass

build m-nocjk999 w_cjk_999_def
weak nocjk999 'step = _utf8_char_step(buf, i)' 'step = 1'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：999 个汉字的链接引用定义被识别并拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（按字节计长 999 限长）：被 999 汉字链接标签回归识破" ok_pass

build m-noatxfilter w_atx_no_refdef
weak noatxfilter 'inline_blocks.append((False, [(cur.content_start() + hm.end(), line_end)]))' 'inline_blocks.append((True, [(cur.content_start() + hm.end(), line_end)]))'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：ATX 标题内的 [demo]: 不当作引用定义" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（允许 ATX 标题做引用定义预处理）：被 ATX 标题反例识破" hit host:port blob

build m-noactive w_nested_shortcut_link
weak noactive 'if opener["active"]:' 'if True:'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：内层简写引用使外层链接失活" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（忽略 opener[active] 失活标记）：被嵌套简写引用回归识破" hit host:port blob

python3 - <<'PY' "$SCAN" "$REF" && rc_span=0 || rc_span=1
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location("scan", pathlib.Path(sys.argv[1]))
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)
ref = sys.argv[2].encode()
# 1. Unicode 大小写折叠完整引用：ς vs Σ，标签内不产代码跨度（即使含反引号）
doc_greek = b"[\xcf\x82 `" + ref + b"`]: https://example.com\n\n[x][\xce\xa3 `" + ref + b"`]\n"
assert mod.markdown_code_spans(doc_greek) == {}, "Unicode casefold (Σ vs ς) 应抑制完整引用标签跨度"
# 2. U+00A0 不换行空格不可剥除：定义无 NBSP 时，含 NBSP 的标签不得当作完整引用标签，必须产出精确字节跨度
doc_nbsp = b"[tag `" + ref + b"`]: https://example.com\n\n[x][\xc2\xa0tag `" + ref + b"`]\n"
spans_nbsp = mod.markdown_code_spans(doc_nbsp)
nbsp_s = doc_nbsp.index(ref, doc_nbsp.index(b"[x]"))
assert spans_nbsp == {nbsp_s + len(ref): nbsp_s}, spans_nbsp
# 3. 目标引用文本本身为 `R` 时，完整引用定义+单次引用标签不产任何代码跨度；对比未定义时产出精确字节跨度
doc_def = b"[`" + ref + b"`]: https://example.com\n\n[text][`" + ref + b"`]\n"
assert mod.markdown_code_spans(doc_def) == {}, "已定义完整引用标签 [`R`] 不应产出代码跨度"
doc_undef = b"[other]: https://example.com\n\n[text][`" + ref + b"`]\n"
spans_undef = mod.markdown_code_spans(doc_undef)
expected_start = doc_undef.index(ref)
expected_end = expected_start + len(ref)
assert spans_undef == {expected_end: expected_start}, spans_undef
PY
check "逐位置跨度断言：Unicode 大小写折叠完整引用与已定义完整引用标签无代码跨度，未定义标签产出精确字节偏移" test "$rc_span" -eq 0

weak nofullref 'if ref_lbl[1] in defined_labels:' 'if False:'
python3 - <<'PY' "$WEAK" "$REF" && rc_mut_fullref=0 || rc_mut_fullref=1
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location("scan", pathlib.Path(sys.argv[1]))
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)
ref = sys.argv[2].encode()
doc_def = b"[`" + ref + b"`]: https://example.com\n\n[text][`" + ref + b"`]\n"
sys.exit(0 if mod.markdown_code_spans(doc_def) != {} else 1)
PY
check "变异（禁用完整引用标签识别）：单次出现跨度断言立刻捕获多出代码跨度" test "$rc_mut_fullref" -eq 0

build m-nonbsp w_nbsp_mismatch
weak nonbsp '.strip(" \t\r\n")' '.strip()'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：首尾含 U+00A0 的标签不匹配普通标签，外层链接保持活性并拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（strip() 无参数剥除 NBSP）：被 U+00A0 边界回归识破" ok_pass

build m-notailfallback w_inline_tail_fail_shortcut
weak notailfallback 'if matched_end is None and try_shortcut:' 'if False:'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：行内尾解析失败后回退到简写引用使外层失活" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（去掉简写引用及行内尾回退）：被行内尾失败回退回归识破" hit host:port blob

build m-validtailprio w_valid_inline_wins
weak validtailprio 'matched_end = _parse_inline_link_tail(buf, index + 1)' 'matched_end = None'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：存在同名简写定义时有效行内尾部仍优先并拦截" hit host:port blob
scan "$WEAK" "$(rev "$R")"; check "变异（放弃有效行内尾部检测）：被同名简写与有效尾部竞争回归识破" ok_pass

build m-nosetextdef w_setext_after_def
weak nosetextdef 'leaf["chunks"].append((line_end, line_end))
            close_leaf()' 'inline_blocks.append((False, leaf["chunks"]))
            leaf = None'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：Setext 标题前合法定义对后续简写引用有效" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（禁止 Setext 块收集引用定义）：被 Setext 标签依赖回归识破" hit host:port blob

build m-nosetext w_bq_setext
weak nosetext 'if in_para and SETEXT_RE.match(tail):' 'if False and in_para and SETEXT_RE.match(tail):'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：引用块内 Setext 闭合前段反引号后有效引用放行" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（去掉 Setext 分支）：被引用块 Setext 回归识破" hit host:port blob

build m-no-oa-us w_token_boundary_openai
weak nooaus '"openai-key": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_-",' '"openai-key": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-",'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：OpenAI 前导紧贴下划线时不匹配" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（OpenAI 前导边界去掉下划线）：被下划线粘连回归识破" hit openai-key blob

build m-no-ghinst-us w_token_boundary_inst
weak noghinstus '"github-installation-token": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_",' '"github-installation-token": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ",'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：新版 GitHub 安装 token 前导紧贴下划线时不匹配" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（新版 GitHub 安装 token 前导边界去掉下划线）：被下划线粘连回归识破" hit github-installation-token blob

echo "== 场景 10: --new-only 只把新增 Git 对象上的命中算数（推送钩子用）=="
R=$TMP/new-only; newrepo "$R"
put "$R/secret.txt" "地址 ${HP}。" $'\n'
put "$R/${HP}/keep.txt" 'plain' $'\n'    # 目录名本身像主机端口：树路径上的命中
commit "$R" hit-in-history
HISTORIC=$(rev "$R")
scan "$SCAN" --new-only "$HISTORIC"
check "没有任何远端跟踪引用时全部对象都算新增：文件内容命中拦截" hit host:port blob
check "树路径上的命中同样拦截" hit host:port tree
check "--new-only 拦截时不回显合成值" lacks "$HP"
check "--new-only 标明只算新增对象" has '只把新增 Git 对象上的命中算数'
git -C "$R" update-ref refs/remotes/origin/main "$HISTORIC"
scan "$SCAN" --new-only "$HISTORIC"
check "同一提交已在远端跟踪引用上：放行" ok_pass
check "报出的新增对象数为 0" has '其中 0 个新增对象'
check "已在远端的树路径命中只给一行说明" has '命中已在远端，本次不重复报告'
scan "$SCAN" "$HISTORIC"
check "不带 --new-only 的发版模式照常拦截历史命中" hit host:port blob
put "$R/clean.txt" 'a fresh file' $'\n'; commit "$R" clean-on-top
scan "$SCAN" --new-only "$(rev "$R")"
check "新增提交干净（新根树原样带着远端已有的路径）：放行" ok_pass
check "新增对象数不含远端已有的历史" has '其中 3 个新增对象'
put "$R/next.txt" "联系 ${MAIL}" $'\n'; commit "$R" new-hit
NEW_HEAD=$(rev "$R")
scan "$SCAN" --new-only "$NEW_HEAD"
check "新增提交带入命中：拦截" hit email blob
check "新增命中不回显合成值" lacks "$MAIL"
check "报告的是新增对象本身" has "blob $(git -C "$R" rev-parse HEAD:next.txt)"
put "$R/docs/${HP}/keep.txt" 'plain' $'\n'; commit "$R" same-name-elsewhere
scan "$SCAN" --new-only "$(rev "$R")"
check "新提交在别的位置放进同样的路径：算新增，拦截" hit host:port tree
# 复用旧子树、换父目录：新提交只把远端已有的目录整体挪到新位置。经过的 tree 对象都是旧的，新的只是完整路径。
put "$R/old-place/inner/${HP}/keep.txt" 'plain' $'\n'; commit "$R" old-place
git -C "$R" update-ref refs/remotes/origin/main "$(rev "$R")"
mkdir -p "$R/moved-place"; git -C "$R" mv old-place/inner moved-place/inner; commit "$R" moved-subtree
MOVED=$(rev "$R")
check "前置：挪动只复用远端已有的子树（内层目录的 tree 对象没变）" test "$(git -C "$R" rev-parse "$MOVED:moved-place/inner")" = "$(git -C "$R" rev-parse origin/main:old-place/inner)"
scan "$SCAN" --new-only "$MOVED"
check "新提交把远端已有的子树原样挪到新目录下（tree 对象都是旧的）：算新增，拦截" hit host:port tree
check "挪动子树的拦截不回显合成值" lacks "$HP"
weak newonlypaths 'if not any(pair[0] not in old_paths for pair in tree_hits.get(oid, ()) if pair[1] == category)' \
  'if oid not in new_ids or not any(pair[0] not in old_paths for pair in tree_hits.get(oid, ()) if pair[1] == category)'
check "准备：变异副本已生成（旧的 tree 对象一律不算新增）" test -s "$WEAK"
scan "$WEAK" --new-only "$MOVED"; check "变异（旧的 tree 对象一律不算新增）：被「挪动远端已有的子树：拦截」识破" ok_pass
git -C "$R" update-ref refs/remotes/origin/main "$MOVED"
scan "$SCAN" --new-only "$MOVED"
check "挪动后的提交已在远端跟踪引用上：放行" ok_pass
put "$R/plain-again.txt" 'plain' $'\n'; commit "$R" clean-again
scan "$SCAN" --new-only "$(rev "$R")"
check "新提交的根树原样带着挪动后的路径：放行" ok_pass
weak newonlyhistory 'old_paths = historical_paths()' 'old_paths = set()'
check "准备：变异副本已生成（不查远端历史里出现过的路径）" test -s "$WEAK"
scan "$WEAK" --new-only "$MOVED"; check "变异（不查远端历史里出现过的路径）：被「挪动后的提交已在远端：放行」识破" hit host:port tree
git -C "$R" -c user.name=fixture -c user.email=fixture@repo tag -a -m "注解里带 ${MAIL}" dirty-tag
scan "$SCAN" --new-only "$(git -C "$R" rev-parse dirty-tag)"
check "新增注解 tag 的消息里有命中：拦截" hit email tag
scan "$SCAN" --new-only
check "--new-only 后面没有对象 ID：拒绝运行" refused '待推送 Git 对象 ID 非法'
scan "$SCAN" --new-only "${HISTORIC:0:8}"
check "--new-only 后面是短哈希：拒绝运行" refused '待推送 Git 对象 ID 非法'
weak newonlyfilter 'if is_new(finding)' 'if True'
scan "$WEAK" --new-only "$HISTORIC"; check "变异（新增过滤去掉，历史命中也当新增）：被「已在远端则放行」识破" refused '发现 2 处新增对象类别命中'
weak newonlygating 'scan_content = content_ids is None or oid in content_ids' 'scan_content = content_ids is None or oid not in content_ids'
scan "$WEAK" --new-only "$NEW_HEAD"; check "变异（只扫描历史对象、不扫描新增对象）：被「新增提交带入命中：拦截」识破" ok_pass
weak newonlyflag 'new_only = bool(roots) and roots[0] == "--new-only"' 'new_only = False'
scan "$WEAK" --new-only "$HISTORIC"; check "变异（不识别 --new-only）：被「已在远端则放行」识破" refused '待推送 Git 对象 ID 非法'

build m-oa-minleft w_token_short
weak oaminleft 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{20,})"' 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{19,}T3BlbkFJ[A-Za-z0-9_-]{20,})"'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：OpenAI 标记左侧不足 20 字符时不匹配" ok_pass
scan "$WEAK" "$(rev "$R")"; check "变异（OpenAI 标记左侧最小长度降到 19）：被 19 字符边界回归识破" hit openai-key blob

weak oaminright 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{20,})"' 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{19,})"'
scan "$WEAK" "$(rev "$R")"; check "变异（OpenAI 标记右侧最小长度降到 19）：被 19 字符边界回归识破" hit openai-key blob

build m-oa-min20 w_openai_proj
weak oaleft21 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{20,})"' 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{21,}T3BlbkFJ[A-Za-z0-9_-]{20,})"'
scan "$SCAN" "$(rev "$R")"; check "强扫描器：20/20 新版 OpenAI key 被拦截" hit openai-key blob
scan "$WEAK" "$(rev "$R")"; check "变异（OpenAI 标记左侧最小长度误升到 21）：被 20/20 命中夹具识破" ok_pass

weak oaright21 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{20,})"' 'rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{21,})"'
scan "$WEAK" "$(rev "$R")"; check "变异（OpenAI 标记右侧最小长度误升到 21）：被 20/20 命中夹具识破" ok_pass

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS + FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
