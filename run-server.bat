@echo off
rem Double-click me. Compiles the project (if needed) and starts the VaultServer
rem backend on http://localhost:8000, opening your browser automatically.
if not exist bin mkdir bin
javac -d bin src\model\*.java src\security\*.java src\pharmacy\*.java src\server\*.java
if %errorlevel% neq 0 (
  echo.
  echo Compilation failed - fix the errors above and run this again.
  pause
  exit /b %errorlevel%
)

rem Open the browser once the server is up (fire-and-forget; the server
rem itself needs a moment to start, so give it a short head start).
start "" cmd /c "timeout /t 2 >nul & start http://localhost:8000/"

echo Starting MediCare Rx on http://localhost:8000 ...
echo Press Ctrl+C in this window to stop the server.
java -cp bin VaultServer %1
pause
