@echo off
if exist out rmdir /s /q out
if exist test-out rmdir /s /q test-out
mkdir out test-out
javac -d out src\*.java || exit /b 1
javac -cp out -d test-out test\*.java || exit /b 1
java -Xmx64m -cp out;test-out CryptoTests || exit /b 1
java -Djava.awt.headless=true -cp out;test-out UiSmokeTest
