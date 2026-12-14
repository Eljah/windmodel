#!/usr/bin/env bash
set -euo pipefail
dir=${1:?case path}
cd "$dir"
for f in levels.bin mast-water.csv; do
  expected=$(awk -v f="$f" '$2==f{print $1}' NUMERICAL_SHA256SUMS.txt)
  test -n "$expected"
  if [[ -f $f.gz ]];then
    actual=$(gzip -dc "$f.gz" | sha256sum | cut -d' ' -f1)
  else
    actual=$(sha256sum "$f"|cut -d' ' -f1)
  fi
  [[ "$expected" == "$actual" ]]
done
awk '$2=="summary.json" || $2=="case.properties" || $2=="metadata.properties" || $2=="diagnostics.csv" || $2=="mast-summary.json"' NUMERICAL_SHA256SUMS.txt |sha256sum -c -
