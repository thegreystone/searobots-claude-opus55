#!/bin/sh
# Development helper: evaluate a submarine (class name) against opponents; results go to $OUT/<tag>-<opp>.txt
# Usage: [CLASSES=dir] ./eval.sh <tag> <subClass> <seed> <threads> opp:games [opp:games ...]
cd "$(dirname "$0")"
TAG=$1; SUB=$2; SEED=$3; THREADS=$4; shift 4
OUT=target/eval; mkdir -p "$OUT"
for spec in "$@"; do
  OPP=${spec%%:*}; GAMES=${spec##*:}
  ./lab.sh "sub=$SUB" vs=$OPP games=$GAMES threads=$THREADS seed=$SEED 2>&1 | grep -E '^(RESULT|  torps|  my deaths|  evades|  avg)' > "$OUT/$TAG-$OPP.tmp"
  mv "$OUT/$TAG-$OPP.tmp" "$OUT/$TAG-$OPP.txt"
done
