@echo off
rem Builds a Windows installer with a bundled Java runtime. Needs JDK 17+ and (for .exe/.msi) the WiX Toolset.
rem For a plain runnable folder without WiX run:  package.bat app-image
if exist out rmdir /s /q out
if exist dist rmdir /s /q dist
if exist installer rmdir /s /q installer
mkdir out dist installer
javac -d out src\*.java || exit /b 1
echo Main-Class: SecureTextApp> manifest.txt
jar --create --file dist\securetext.jar --manifest manifest.txt -C out . || exit /b 1
del manifest.txt
set TYPE=
if not "%1"=="" set TYPE=--type %1
jpackage %TYPE% --name SecureText --app-version 1.0.0 --input dist --main-jar securetext.jar --main-class SecureTextApp --win-menu --win-shortcut --win-dir-chooser --dest installer
echo Done. See the installer folder.
