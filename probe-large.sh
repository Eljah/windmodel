set -eu
mkdir -p probes
for n in "$@";do
sed -e "s/g1056/g$n/g;s/^nx=.*/nx=$n/;s/^ny=.*/ny=$n/;s@^output=.*@output=probes/g$n@;s/end_time_s=.*/end_time_s=1.0/;s/output_every=10/output_every=1/" cases/uslon-expanded-mast15/g1056/from-135.properties > probes/g$n.properties
java -Xmx8704m -XX:+UseSerialGC -XX:NewSize=128m -XX:MaxNewSize=128m -XX:MinHeapFreeRatio=5 -XX:MaxHeapFreeRatio=10 -Dwind.fastScans=true -Dwind.mg.lineTileRows=1 -Dwind.mg.regularPlanes=true -Dwind.compact=true -Dwind.mg=true -Dwind.mg.interpolation=linear -Dwind.mg.firstHorizontalFactor=2 -Dwind.threads=7 -cp "${CP:-target/classes}" solver.verified.WindSimulation probes/g$n.properties > probes/$n.log 2>&1 || { tail probes/$n.log; exit 1; }
tail -3 probes/$n.log
done
