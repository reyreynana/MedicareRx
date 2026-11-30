@echo off
if not exist bin mkdir bin
javac -d bin src\model\*.java src\security\*.java src\pharmacy\*.java src\server\*.java
if %errorlevel% neq 0 exit /b %errorlevel%
java -cp bin server.VaultServer
