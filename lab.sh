#!/bin/sh
# Development helper: run the MatchLab on compiled classes (after `mvn test-compile` and
# `mvn dependency:build-classpath -Dmdep.outputFile=target/cp.txt -Dmdep.includeScope=test`).
# CLASSES overrides the class directories, e.g. a separate compile for an A/B experiment that must
# not disturb runs in progress.
cd "$(dirname "$0")"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) SEP=';' ;;
  *) SEP=':' ;;
esac
CLASSES=${CLASSES:-"target/classes${SEP}target/test-classes"}
exec java -XX:+UseZGC -Xmx8g -cp "${CLASSES}${SEP}$(cat target/cp.txt)" se.hirt.searobots.sub.opus55.lab.MatchLab "$@"
