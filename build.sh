#!/bin/sh
mkdir -p out && javac -d out src/*.java && echo "Build OK. Run ./run-gui.sh"
