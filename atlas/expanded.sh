#!/usr/bin/env bash
set -euo pipefail
n=${1:-132}
d=$(printf '%03d' "$((10#${2:-135}))")
[[ $n =~ ^[0-9]+$ && $((10#$d%15)) == 0 && $((10#$d)) -lt 360 ]]
dir=results/expanded-$n
mkdir -p "$dir"
dem=1057
if [[ $n == 132 || $n == 264 ]];then dem=$((n+1));fi
sed "s/g1056/g$n/g;s/^nx=.*/nx=$n/;s/^ny=.*/ny=$n/;s/dem_1057/dem_$dem/;s/135/$d/g;s@^output=.*@output=$dir/d$d@;" cases/uslon-expanded-mast15/g1056/from-135.properties > "$dir/$d.properties"
if [[ ! -f $dir/d$d/COMPLETED ]];then
java -Xmx${HEAP:-700m} -XX:+UseSerialGC -Dwind.threads=${THREADS:-1} -Dwind.fastScans=true -Dwind.mg.lineTileRows=1 -Dwind.mg.regularPlanes=true -Dwind.mg=true -Dwind.mg.interpolation=linear -Dwind.mg.firstHorizontalFactor=2 -Dwind.levels=true -Dwind.checkpoint.every=200 -Dwind.resume=true -cp "${CP:-target/classes}" solver.verified.WindSimulation "$dir/$d.properties"
fi
cmp "$dir/$d.properties" "$dir/d$d/case.properties"
(cd "$dir/d$d" && test -s levels.bin && sha256sum -c NUMERICAL_SHA256SUMS.txt)
