#!/bin/sh
# Build and start ShieldBank. Needs: sudo apt install default-jdk libxerial-sqlite-jdbc-java
set -e
cd "$(dirname "$0")"
J=/usr/share/java
CP="$J/sqlite-jdbc.jar:$J/slf4j-api.jar:$J/slf4j-nop.jar"
rm -rf out && mkdir out
javac -d out -cp "$CP" src/ShieldBank/*.java
exec java -cp "out:$CP" ShieldBank.Main
