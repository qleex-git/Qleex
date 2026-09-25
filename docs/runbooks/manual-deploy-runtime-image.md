# Ручной деплой: runtime-only образы (`Dockerfile.runtime`)

Обходной путь сборки образов **с Mac, минуя CI**. Нужен, пока workflow
«Deploy on VM» сломан, и как аварийный вариант, когда CI недоступен.

Есть в обоих репозиториях:

| Репо | Файл | Что копирует |
|---|---|---|
| `qleex-git/Qleex` | `Dockerfile.runtime` | `build/libs/app.jar` + otel-агент |
| `qleex-git/qleex-web` | `Dockerfile.runtime` | `.next/standalone`, `.next/static`, `public` |

## Зачем он отдельно от канонического `Dockerfile`

Канонический `Dockerfile` — multi-stage: компиляция происходит **внутри**
образа. На Mac (arm64) для прод-образа (amd64) это означает сборку под QEMU:

- бэкенд — эмулированный Gradle-компайл занимает десятки минут и требует
  сеть внутри buildkit;
- фронтенд — `next build` под QEMU просто падает (ломаются `sharp` и Turbopack).

`Dockerfile.runtime` убирает build-стадию целиком: артефакт собирается на хосте
нативно, а образ — это «базовый рантайм + COPY». Артефакты арх-независимы
(JVM-байткод; JS Next standalone), поэтому amd64-образ из них собирается честно.

**Runtime-стадия скопирована с канонического Dockerfile один в один**: тот же
pinned digest базового образа, тот же UID/GID, тот же healthcheck и entrypoint.
При изменении канонического Dockerfile — синхронизировать оба.

## Пререквизиты (грабли)

### Бэкенд: otel-агент надо положить руками

Канонический Dockerfile тянет OpenTelemetry-агент `ADD`-ом с GitHub Releases.
`Dockerfile.runtime` — **нет** (чтобы не зависеть от сети внутри buildkit), он
делает `COPY build/libs/opentelemetry-javaagent.jar`. На чистом клоне этого
файла не будет, и сборка упадёт невнятным `file not found`.

```bash
# один раз, версию сверять с каноническим Dockerfile
curl -fsSL -o build/libs/opentelemetry-javaagent.jar \
  https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/latest/download/opentelemetry-javaagent.jar
```

Агент по умолчанию выключен (`OTEL_JAVAAGENT_ENABLED=false`), включается
переменной окружения — образ пересобирать не нужно.

### Фронтенд: прод-флаги вшиваются на этапе сборки

`NEXT_PUBLIC_*` инлайнятся в бандл при `next build`. Собирать нужно **с
прод-значениями**, иначе в прод уедет сборка с локальными флагами и, например,
не включится web-push или phone-auth.

## Сборка и публикация

### Бэкенд

```bash
cd ~/Documents/projects/Qleex
./gradlew clean bootJar                 # -> build/libs/app.jar
docker build --platform linux/amd64 -f Dockerfile.runtime -t cr.yandex/<registry>/qleex:<tag> .
docker push cr.yandex/<registry>/qleex:<tag>
```

### Фронтенд

```bash
cd ~/Documents/projects/qleex-web
npm ci
npm run build                           # с прод NEXT_PUBLIC_* в окружении
docker build --platform linux/amd64 -f Dockerfile.runtime -t cr.yandex/<registry>/qleex-web:<tag> .
docker push cr.yandex/<registry>/qleex-web:<tag>
```

`Dockerfile.runtime.dockerignore` рядом с каждым файлом отдаёт в контекст
минимум (BuildKit предпочитает `<dockerfile>.dockerignore` корневому
`.dockerignore`). Во фронтенде в ignore-листе `node_modules` **без** `**/` —
это осознанно: паттерн матчит только корневой каталог, а собственный
`node_modules` внутри `.next/standalone` обязан уехать в образ.

## Перед push в registry

Docker-авторизация протухает (IAM-токен живёт ~12 ч) — и на Mac, и на VM, но
обновляется по-разному:

```bash
# Mac (push): токен из локального профиля yc
yc iam create-token | docker login --username iam --password-stdin cr.yandex

# VM (pull): профиля yc там НЕТ намеренно (см. bootstrap-vm.sh §5b) — токен
# сервисного аккаунта берётся из metadata-сервиса инстанса
ssh -i ~/.ssh/qleex_prod ubuntu@<IP> 'curl -sf -H "Metadata-Flavor: Google" \
  http://169.254.169.254/computeMetadata/v1/instance/service-accounts/default/token \
  | jq -r .access_token | docker login --username iam --password-stdin cr.yandex'
```

Дальше — по `docs/runbooks/deploy-rollback.md`. На VM `docker compose`
запускать с `--env-file .env.prod`, иначе переменные не подхватятся.

## Проверка

```bash
docker run --rm -p 8080:8080 --env-file .env.prod cr.yandex/<registry>/qleex:<tag>
curl -fsS localhost:8080/actuator/health
```

Healthcheck внутри образа дергает тот же эндпоинт (`/healthz` у фронтенда),
поэтому `docker ps` покажет `healthy` только при реально поднявшемся приложении.
