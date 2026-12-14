#!/usr/bin/env bash
# Usage after Maven build and PrepareExpandedTerrain: bash atlas/refine.sh 64 6
set -euo pipefail
n=${1:-64}
export n
export CP=${CP:-target/classes}
[[ $n =~ ^[0-9]+$ && $n -ge 48 ]]
mkdir -p cases/mast$n results/mast$n
for i in $(seq -w 0 15 345);do
  sed "s/nx=48/nx=$n/;s/ny=48/ny=$n/;s@output=.*@output=results/mast$n/d$i@;s/135/$i/g;s/case_name=/case_name=g$n-/" cases/uslon-mast15/from-135.properties > cases/mast$n/d$i.properties
  if [[ -f results/mast$n/d$i/COMPLETED ]];then
    (cd results/mast$n/d$i && sha256sum -c NUMERICAL_SHA256SUMS.txt >&2)
    cmp cases/mast$n/d$i.properties results/mast$n/d$i/case.properties >&2 || exit 1
  else
    if [[ -d results/mast$n/d$i ]];then mv "results/mast$n/d$i" "results/mast$n/partial-$i-$(date +%s)"; fi
    echo "$i"
  fi
done | xargs -r -P "${2:-4}" -I DIR sh -ec '
java -Xmx${HEAP:-360m} -XX:+UseSerialGC -Dwind.threads=1 -Dwind.fastScans=true -Dwind.mg=true -Dwind.mg.interpolation=linear -Dwind.mg.firstHorizontalFactor=2 -cp "$CP" solver.verified.WindSimulation cases/mast$n/dDIR.properties > results/mast$n/DIR.log 2>&1
cd results/mast$n/dDIR && sha256sum -c NUMERICAL_SHA256SUMS.txt'
java -Xmx400m atlas/Tiles.java results/mast$n "$n"
