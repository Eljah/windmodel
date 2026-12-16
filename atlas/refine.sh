#!/usr/bin/env bash
set -euo pipefail
bash atlas/restore.sh "$N"
if [[ $N == 528 ]]; then
  java atlas/LocalDomain.java
  sed -i 's/length_x_m=22000/length_x_m=10000/;s/length_y_m=22000/length_y_m=10000/;s/uslon-expanded-mast15-g/uslon-local-mast15-g/' cases/uslon-expanded-mast15/g1056/from-135.properties
fi
if [[ ${1:-} != publish ]]; then
  bash atlas/expanded.sh "$N" "$D"
  bash atlas/archive-case.sh "$N" "$D"
  exit
fi
for d in {0..345..15}; do
  bash atlas/check-fields.sh "archive/g$N/d$(printf %03d "$d")"
done
java -Xmx4g -Dwind.local=$([[ $N == 528 ]] && echo true || echo false) atlas/Tiles.java "archive/g$N" "$N" expanded
git config user.name 'github-actions[bot]'
git config user.email '41898282+github-actions[bot]@users.noreply.github.com'
branch="atlas-$N-$GITHUB_RUN_ID"
git add -f site/base.js
for d in {0..345..15}; do
  git add -f "archive/g$N/d$(printf %03d "$d")" "site/d$d.js" site/h{15,30,50,100,200}d"$d".js
  if (( d % 90 == 75 )); then
    git commit -m "Archive validated fields and tiles through $d degrees"
    git push origin "HEAD:refs/heads/$branch"
  fi
done
# Publish only a tiny pointer, after all 144 layers are available.
sha=$(git rev-parse HEAD)
git fetch --depth=1 origin gh-pages
# Keep generated domain files in the solver checkout.
pages=$(mktemp -d)
git worktree add --detach "$pages" FETCH_HEAD
trap 'git worktree remove "$pages"' EXIT
(
  cd "$pages"
  file="grid-$N.json"
  if [[ -e $file ]]; then
    test ! -L "$file"
    grep -Eq "^\\{\"sha\":\"[0-9a-f]{40}\",\"n\":$N\\}$" "$file"
    test "$(wc -l < "$file")" -eq 1
  fi
  printf '{"sha":"%s","n":%d}\n' "$sha" "$N" > "$file"
  git add -f "$file"
  git diff --cached --quiet && exit 0
  git commit -m "Activate validated $N grid for all 24 directions"
  git push origin HEAD:refs/heads/gh-pages
)
