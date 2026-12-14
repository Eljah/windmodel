#!/usr/bin/env bash
set -euo pipefail
n=${1:?grid}
mkdir -p data/uslon-expanded
for f in water_mask_1056.u8 elevation_nodes_1057.f32; do
  gzip -dc "atlas/$f.gz" >"data/uslon-expanded/$f"
done
if [[ $n == 132 || $n == 264 ]];then
  f=verkhny_uslon_expanded_dem_$((n+1)).csv
  gzip -dc "atlas/$f.gz" >"data/uslon-expanded/$f"
else
  java atlas/DemCache.java unpack data/uslon-expanded/verkhny_uslon_expanded_dem_1057.csv
  echo '8170355756e59bbeee9b109b625503dc2ca7d4a60e63fd4ef052e98e640d29ac  data/uslon-expanded/verkhny_uslon_expanded_dem_1057.csv' | sha256sum -c -
fi
