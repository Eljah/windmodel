#!/usr/bin/env bash
# Run from the project root. Only static files go into the gh-pages tree.
set -euo pipefail
n=${1:?grid size required}
[[ $n =~ ^[0-9]+$ && $n -ge 48 ]]
dir=atlas/runs/g$n
if [[ $n == 48 ]]; then dir=results/uslon-mast15; fi
java -Xmx512m atlas/Tiles.java "$dir" "$n"
git fetch origin gh-pages
old=$(git rev-parse FETCH_HEAD)
prev=$(git show "$old":index.html | sed -n 's/^const layers={},n=\([0-9]*\),q=.*/\1/p')
[[ $prev =~ ^[0-9]+$ ]] || { echo 'Unknown site version'; exit 1; }
if (( n < prev )); then echo "Already published a finer grid ($prev)"; exit 1; fi
tmp=$(mktemp -d)
trap 'rm -f "$tmp/index" "$tmp/index.lock"; rmdir "$tmp"' EXIT
export GIT_INDEX_FILE="$tmp/index"
git read-tree --empty
extra=()
if [[ -f $dir/d000/levels.bin.gz || -f $dir/d000/levels.bin ]];then
  for d in $(seq 0 15 345);do extra+=("h15d$d.js");done
fi
for name in .nojekyll index.html base.js $(seq 0 15 345 | sed 's/^/d/;s/$/.js/') "${extra[@]}"; do
  test -s "site/$name"
  blob=$(git hash-object -w "site/$name")
  git update-index --add --cacheinfo "100644,$blob,$name"
done
tree=$(git write-tree)
unset GIT_INDEX_FILE
if [[ $tree == $(git rev-parse "$old^{tree}") ]]; then echo 'Already up to date'; exit 0; fi
new=$(git commit-tree "$tree" -p "$old" -m "Publish 24 mast fields at $n x $n x 72 after 1800 s")
git push origin "$new:refs/heads/gh-pages"
