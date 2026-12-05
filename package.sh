#!/bin/sh
# Builds a self-contained desktop app (bundled Java runtime, no Java needed on the target PC).
# Needs a full JDK 17+ (javac, jar, jpackage). Output goes to ./installer
#   Linux : .deb / app-image      macOS : .dmg / .app      Windows: use package.bat
# Optional: ./package.sh app-image   (a plain runnable folder, no installer tools needed)
set -e
TYPE="${1:-}"
rm -rf out dist installer && mkdir -p out dist installer
javac -d out src/*.java
printf 'Main-Class: SecureTextApp\n' > manifest.txt
jar --create --file dist/securetext.jar --manifest manifest.txt -C out .
rm -f manifest.txt
if [ -n "$TYPE" ]; then TYPE_ARG="--type $TYPE"; else TYPE_ARG=""; fi
jpackage $TYPE_ARG --name SecureText --app-version 1.0.0 \
  --input dist --main-jar securetext.jar --main-class SecureTextApp \
  --description "Encrypt text, images, videos, documents and folders" \
  --dest installer
echo "Done. See the installer/ folder."
