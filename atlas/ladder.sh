#!/usr/bin/env bash
# Explicitly invoked, bounded refinement. No background schedule.
set -euo pipefail
test "$#" -gt 0 || { echo 'Usage: bash atlas/ladder.sh 64 80 96 112 128'; exit 2; }
branch=$(git branch --show-current)
[[ $branch == feat/uslon-tiles ]]
git diff --cached --quiet
mvn -B package
java -Xmx1g -cp target/classes solver.verified.PrepareExpandedTerrain --source-dir data/uslon-expanded/sources --output-dir data/uslon-expanded --download
last=47
for n in "$@"; do
  [[ $n =~ ^[0-9]+$ && $n -gt $last ]]
  last=$n
  bash atlas/refine.sh "$n" "${JOBS:-4}"
  # Keep full outputs in the local results directory. Git gets the slices only.
  for d in results/mast"$n"/d???; do
    dest="atlas/runs/g$n/${d##*/}"
    mkdir -p "$dest"
    cp "$d"/{mast-water.csv,summary.json,mast-summary.json,diagnostics.csv,case.properties} "$dest/"
    git add -f -- "$dest"
  done
  if ! git diff --cached --quiet; then git commit -m "Validate 24 complete 1800 s wind slices at grid $n"; fi
  git push origin "HEAD:refs/heads/$branch"
  bash atlas/publish.sh "$n"
done
