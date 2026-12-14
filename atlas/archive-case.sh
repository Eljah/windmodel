#!/usr/bin/env bash
set -euo pipefail
n=${1:?grid size}
d=$(printf '%03d' "$((10#${2:?direction}))")
dir="results/expanded-$n/d$d"
dest="archive/g$n/d$d"
test -f "$dir/COMPLETED"
(cd "$dir" && sha256sum -c NUMERICAL_SHA256SUMS.txt)
mkdir -p "$dest"
cp "$dir"/{summary.json,mast-summary.json,diagnostics.csv,case.properties,metadata.properties,NUMERICAL_SHA256SUMS.txt} "$dest/"
for file in mast-water.csv levels.bin;do
  gzip -cn "$dir/$file" > "$dest/$file.gz"
done
bash atlas/check-fields.sh "$dest"
