#!/usr/bin/env bash
# 上传新包前执行，脚本与 docker-compose.yml 同级。
set -euo pipefail
umask 077
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
cd "$root"
src=yudao-server/yudao-server.jar
shopt -s nullglob
find_archive() {
  local files=("$1"/dist*.{zip,tar.gz,tgz,7z,rar} "$1"/dist/dist*.{zip,tar.gz,tgz,7z,rar})
  if (( ${#files[@]} != 1 )); then
    echo "请在 $root/$1 或其 dist 子目录中保留唯一的 dist 压缩包，当前匹配 ${#files[@]} 个。" >&2
    exit 1
  fi
  printf '%s\n' "${files[0]}"
}
web_src=$(find_archive yudao-ui-admin)
app_src=$(find_archive yudao-ui-uniapp)
for file in "$src" "$web_src" "$app_src"; do
  if [[ ! -f "$file" || ! -s "$file" || ! -r "$file" ]]; then
    echo "备份失败，文件缺失、为空或不可读：$root/$file" >&2
    exit 1
  fi
done

stamp=$(date '+%Y-%m-%d_%H%M%S')
day="$root/backup/${stamp%_*}"
mkdir -p -- "$day"
tmp=$(mktemp -d "$day/.tmp.XXXXXXXX")
cleanup() {
  rm -f -- "$tmp/server.jar" "$tmp/web" "$tmp/app"
  rmdir -- "$tmp"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

copy_checked() {
  cp -- "$1" "$2"
  cmp -- "$1" "$2"
}
copy_checked "$src" "$tmp/server.jar"
copy_checked "$web_src" "$tmp/web"
copy_checked "$app_src" "$tmp/app"

# 三个文件共用时间和序号。用硬链接占用本次编号，避免并发覆盖。
archive_ext() {
  if [[ $1 == *.tar.gz ]]; then
    echo tar.gz
  else
    echo "${1##*.}"
  fi
}
web_ext=$(archive_ext "$web_src")
app_ext=$(archive_ext "$app_src")
base=${stamp//-/}
tag=$base
n=0
while true; do
  jar="$day/yudao-server_$tag.jar"
  web="$day/web_$tag.$web_ext"
  app="$day/app_$tag.$app_ext"
  if [[ ! -e "$web" && ! -e "$app" ]]; then
    if ln -T -- "$tmp/server.jar" "$jar" 2>/dev/null; then
      break
    elif [[ ! -e "$jar" && ! -L "$jar" ]]; then
      echo "备份失败，无法创建 $jar" >&2
      exit 1
    fi
  fi
  n=$((n + 1))
  tag="${base}_$n"
done
if ! ln -T -- "$tmp/web" "$web"; then
  rm -f -- "$jar"
  exit 1
fi
if ! ln -T -- "$tmp/app" "$app"; then
  rm -f -- "$jar" "$web"
  exit 1
fi
printf '备份成功，已校验\n%s\n%s\n%s\n' "$jar" "$web" "$app"
