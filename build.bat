@echo off
if not exist out mkdir out
javac -d out src\*.java && echo Build OK. Run run-gui.bat
