#!/bin/sh
# Compiles sources + tests, then runs (1) engine tests with a deliberately small heap and
# (2) the headless end-to-end UI test (no display needed).
# Add -Dshots=<folder> to the second java command to also write screenshots.
set -e
rm -rf out test-out && mkdir -p out test-out
javac -d out src/*.java
javac -cp out -d test-out test/*.java
java -Xmx64m -cp out:test-out CryptoTests
java -Djava.awt.headless=true -cp out:test-out UiSmokeTest
