#!/usr/bin/env bash
set -euo pipefail
# Render in an empty staging tree. A partial build never touches the live site.
root=$(pwd)
n=${1:?grid size}
dir=${2:?directory with 24 numerical fields}
target=${3:-staged}
for d in $(seq -w 0 15 345);do bash atlas/check-fields.sh "$dir/d$d";done
java atlas/Validate.java "$dir" "$n"
test ! -e "$target"
mkdir "$target"
ln -s "$root/data" "$target/data"
ln -s "$root/atlas" "$target/atlas"
cd "$target"
java -Xmx3g atlas/Tiles.java "$root/$dir" "$n" expanded
test "$(find site -name '*.js'|wc -l)" -eq 145
test "$(du -sb site|cut -f1)" -lt 950000000
