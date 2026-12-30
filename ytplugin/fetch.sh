#!/bin/sh
# Puts SmartTube's YouTube library in upstream/ at the commits its latest stable release
# (tag like 33.07s; SmartTube also posts notices as releases) uses. Prints the release tag. Usage: ./fetch.sh [tag]
set -e
cd "$(dirname "$0")"
TAG="$1"
shift $# 2>/dev/null || true
if [ -z "$TAG" ]; then
  PY=$(command -v python3 || command -v python)
  set -- -s
  [ -n "$GH_TOKEN" ] && set -- -s -H "Authorization: Bearer $GH_TOKEN"
  TAG=$(curl "$@" "https://api.github.com/repos/yuliskov/SmartTube/releases?per_page=20" \
    | "$PY" -c "import json,re,sys; print(next(r['tag_name'] for r in json.load(sys.stdin) if not r['prerelease'] and not r['draft'] and re.fullmatch(r'[0-9.]+s', r['tag_name'])))")
fi
rm -rf upstream && mkdir upstream && cd upstream
git init -q st && cd st
git remote add origin https://github.com/yuliskov/SmartTube
git fetch -q --depth 1 origin "refs/tags/$TAG:refs/tags/$TAG"
MSC=$(git ls-tree "$TAG" MediaServiceCore | awk '{print $3}')
SHM=$(git ls-tree "$TAG" SharedModules | awk '{print $3}')
cd .. && rm -rf st
for p in "MediaServiceCore $MSC" "SharedModules $SHM"; do
  set -- $p
  git init -q "$1" && (cd "$1" && git remote add origin "https://github.com/yuliskov/$1" && git fetch -q --depth 1 origin "$2" && git checkout -q FETCH_HEAD)
done
# MediaServiceCore looks for its SharedModules next to it.
rm -rf MediaServiceCore/SharedModules
echo "$TAG" > tag.txt
echo "$TAG"
