@echo off
cd /d "%~dp0"
docker info >nul 2>&1 || (echo Start Docker Desktop in Linux mode first. & exit /b 1)
if not exist runtime-logs mkdir runtime-logs
if exist offline\images.tar (
  docker image inspect exam/maven:offline >nul 2>&1 || docker load -i offline\images.tar || exit /b 1
  if not exist .env (
    echo MAVEN_BASE=exam/maven:offline>.env
    echo MAVEN_FLAGS=-o>>.env
  )
  docker compose -f compose.jenkins.yaml up -d --no-build --pull never || exit /b 1
) else (
  docker compose -f compose.jenkins.yaml up -d --build || exit /b 1
)
echo Wait for Jenkins, then open http://localhost:8090/job/exchange/
echo User: admin. Password:
docker compose -f compose.jenkins.yaml exec -T jenkins sh -c "for i in $(seq 1 150); do if [ -s /var/jenkins_home/exam-password ]; then cat /var/jenkins_home/exam-password; exit 0; fi; sleep 2; done; exit 1"
if errorlevel 1 docker compose -f compose.jenkins.yaml logs --tail 50
pause
