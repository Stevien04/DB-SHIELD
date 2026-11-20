@echo off
title DB-Shield - localhost
cd /d "%~dp0"
set BACKEND_PORT=8081
echo === Verificando Docker ===
docker info >nul 2>&1
if errorlevel 1 (
  echo Iniciando Docker Desktop...
  start "" "C:\Program Files\Docker\Docker\Docker Desktop.exe"
  :esperar
  timeout /t 5 /nobreak >nul
  docker info >nul 2>&1
  if errorlevel 1 goto esperar
)
echo === Levantando DB-Shield (puede tardar varios minutos la primera vez) ===
docker compose up -d --build
if errorlevel 1 (
  echo.
  echo ERROR al levantar los contenedores. Revisa el mensaje de arriba.
  pause
  exit /b 1
)
docker compose ps
echo.
echo Esperando a que el backend responda...
timeout /t 20 /nobreak >nul
start "" http://localhost
echo.
echo Aplicacion: http://localhost
echo Grafana:    http://localhost:3000
echo Para apagar: docker compose down
pause
