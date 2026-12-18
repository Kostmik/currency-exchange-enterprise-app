# Учебный стенд обмена валюты

Стенд показывает путь запроса курса и операции обмена через шлюз, а также ограниченные повторы безопасного чтения, таймауты, идемпотентность команд и распределённую трассировку.

## Архитектура

`gateway-service → exchange-service → rates-service`

`exchange-service → RabbitMQ → audit-service`

- `gateway-service` выполняет вход через Keycloak, хранит серверную сессию в Redis и проксирует API.
- `exchange-service` выдаёт котировки через внутренний сервис и создаёт операции обмена.
- `rates-service` возвращает демонстрационные курсы относительно USD (USD, EUR, RUB и GBP).
- `audit-service` получает события завершённых обменов и хранит свой журнал в отдельной БД.
- PostgreSQL хранит операции и результат идемпотентного запроса. Для учебного стенда курсы фиксированы и не являются финансовым предложением.

## Запуск на зачёте

Нужен Docker Desktop с Linux-контейнерами и Compose v2. Скопируйте проект на локальный диск, например в C:\exchange. Запустите Docker Desktop и дождитесь готовности движка. На занятие берите копию исходников и заранее подготовленный архив образов. Установленные на компьютере Java, Maven и Jenkins не требуются.

1. Откройте в корне проекта `start.cmd`. Он поднимает Jenkins и выводит локальный пароль администратора. Если окно закрыли, повторно получите пароль командой `docker compose -f compose.jenkins.yaml exec -T jenkins cat /var/jenkins_home/exam-password`.
2. Откройте [Jenkins](http://localhost:8090/job/exchange/), войдите как `admin`, нажмите **Build Now**. В Console Output покажите стадии проверки конфигурации, сборки, запуска и проверки готовности. Дождитесь SUCCESS. При первом запуске с интернетом скачиваются образы и зависимости.
3. Выполните `docker compose ps` и `docker stats --no-stream`. У четырёх приложений ожидается healthy. Откройте [обменник](http://localhost:8088), войдите как `editor` с паролем `editor`, запросите курс, обменяйте 100 USD на EUR. Повторите несколько раз с разными суммами.
4. Откройте [Grafana](http://localhost:3000/d/exchange-exam) как `admin` с паролем `admin-dev-only`. Через 15–30 секунд покажите метрики и таблицу трасс. Для отдельных запросов в Explore выберите Tempo, режим TraceQL, запрос `{ resource.service.name = "gateway-service" }`. Откройте свежий Trace ID и сравните длительности серверных и клиентских спанов. При отсутствии трафика p95 может быть пустым.
5. Измените текст внутри `<h1>` в `gateway-service/src/main/resources/static/index.html`. Сохраните, нажмите Build Now и после SUCCESS обновите страницу через Ctrl+F5. Перезапуск одного экземпляра может дать короткую паузу. Данные хранятся в именованных томах. До и после покажите одну и ту же операцию:

```powershell
docker compose exec -T postgres psql -U course -d exchange -c "SELECT id, amount, created_at FROM exchange_operations ORDER BY created_at DESC LIMIT 5"
```

### Что рассказать

Браузер обращается к шлюзу на 8088. Keycloak выполняет вход, а шлюз хранит сессии в Redis и передаёт токен обменнику. Внешний адрес издателя остаётся localhost на порту 8085. Внутри сети Docker шлюз получает токены и открытые ключи у keycloak на порту 8080. Обменник берёт курс через Toxiproxy и записывает операцию в PostgreSQL. Outbox доставляет событие через RabbitMQ в аудит, у которого отдельная БД. Prometheus опрашивает служебные порты, Collector отправляет трассы в Tempo, Alloy читает файлы логов для Loki.

В Dockerfile Maven собирает общий модуль событий и четыре приложения. Каждый конечный образ содержит JRE и один JAR. Jenkins читает локальную папку /project и вызывает Compose через Docker socket. Поэтому изменения исходников доступны без GitHub. Jenkinsfile перечитывается при запуске Jenkins. При изменении самого Jenkinsfile выполните `docker compose -f compose.jenkins.yaml restart jenkins`. Доступ к сокету даёт Jenkins управление Docker хоста. Используйте доверенный проект на локальном учебном компьютере.

### Флешка для работы без сети

На компьютере с интернетом из корня исходников выполните в PowerShell:

```powershell
.\scripts\prepare-usb.ps1
```

Дождитесь Ready. Скрипт готовит Jenkins с плагинами, образы приложений, инфраструктуру, JRE и образ Maven с зависимостями. Скопируйте исходники вместе с `offline/images.tar` на носитель exFAT или NTFS. Не переносите старые .env, .git, runtime-logs, .idea и target. Архив не содержит данных томов. Используйте ту же архитектуру процессора и стандартный Docker Desktop builder. До зачёта проверьте запуск с отключённой сетью на чистой машине.

В аудитории распакуйте исходники, положите рядом с compose.yaml папку offline с images.tar и запустите start.cmd. Он загрузит образы и создаст локальный .env с MAVEN_BASE=exam/maven:offline и MAVEN_FLAGS=-o. Изменение текста или кода возможно с имеющимися зависимостями. Для новых библиотек подготовьте архив повторно.

### Резервный запуск и диагностика

Без Jenkins запустите весь стенд из корня командой `docker compose up -d --build --wait --wait-timeout 360`. Если образы уже загружены, для быстрого показа без пересборки используйте `docker compose up -d --no-build --pull never --wait --wait-timeout 360`.

| Симптом | Действия |
| --- | --- |
| Ошибка YAML или переменной | `docker compose config --quiet`, затем `docker compose config --services`. Проверьте отступы и .env. |
| Контейнер не готов | `docker compose ps -a`, затем `docker compose logs --tail 60 exchange-service`. Проверьте адрес, порт и путь /readyz. |
| База недоступна | Из приложения адрес postgres:5432, с компьютера 127.0.0.1:5433. При конфликте меняйте только левый порт публикации. |
| Панель пустая | Проверьте [targets](http://localhost:9090/targets), затем запрос и диапазон времени панели. Для трасс проверьте `docker compose logs --tail 40 otel-collector tempo`. |
| Ошибка сборки | Откройте Console Output и найдите первую ошибку. Проверьте build.context, COPY, наличие образов и свободное место. Стадия сборки заканчивается до замены работающих контейнеров. |
| Сломано обновление | Верните последнюю рабочую версию исходников и снова запустите Build Now. Автоматического отката схемы БД нет. |

После правок Compose примените `docker compose up -d --build`. Остановка с сохранением данных — `docker compose down`, затем `docker compose -f compose.jenkins.yaml down`. Не добавляйте флаг -v, он удаляет тома.

## Адреса

| Компонент | Адрес |
| --- | --- |
| Обменник / вход Keycloak | `http://localhost:8088` / `http://localhost:8085` |
| Exchange API / Rates API | `http://localhost:8080` / `http://localhost:8083` |
| PostgreSQL обменов / аудита | `127.0.0.1:5433`, база `exchange` / `127.0.0.1:5434`, база `audit` |
| Аудит / метрики аудита | `http://localhost:8081` / `http://localhost:9081/actuator/prometheus` |
| RabbitMQ Management | `http://localhost:15672` |
| TCP proxy / управление proxy | `http://localhost:8666` / `http://localhost:8474` |
| Метрики exchange / rates / gateway | `http://localhost:9080/actuator/prometheus` / `http://localhost:9083/actuator/prometheus` / `http://localhost:9088/actuator/prometheus` |
| Grafana / Prometheus / Tempo / Loki | `http://localhost:3000` / `http://localhost:9090` / `http://localhost:3200` / `http://localhost:3100` |

Учётные данные локального стенда: Keycloak `editor` / `editor`; Grafana `admin` / `admin-dev-only`.

## API

После входа через страницу шлюза:

- `GET /api/rates/USD` — получить курс валюты к USD;
- `POST /api/exchanges` — создать обмен с заголовком `Idempotency-Key` и телом, например `{"fromCurrency":"USD","toCurrency":"EUR","amount":100}`;
- `GET /bff/me` — проверить текущую сессию;
- `GET /bff/csrf` — получить CSRF-токен перед POST из браузера.

Повтор POST с тем же ключом и теми же параметрами возвращает сохранённый результат; тот же ключ с другим телом даёт `422`. Первый результат возвращает `201`, повтор — `200` и `Idempotency-Replayed: true`. В демонстрационной модели нет реальных денежных счетов и списаний.

Для вычисления валютной пары `exchange-service` делает один безопасный внутренний GET к `/internal/exchange-rate?from=USD&to=EUR`. При обновлении существующей базы миграция сохраняет старые таблицы под именами `legacy_*`; новые запросы к ним не обращаются.

## Проверки и наблюдаемость

```powershell
.\scripts\smoke-health.ps1
.\scripts\invoke-rate.ps1 | Format-List
.\scripts\verify-idempotency.ps1 | Format-List
.\scripts\verify-resilience.ps1 | Format-List
.\scripts\verify-messaging.ps1 | Format-List
.\scripts\verify-tracing.ps1 | Format-List
.\scripts\verify-observability.ps1 | Format-List
```

Для сетевого опыта:

```powershell
try {
    .\scripts\set-network-fault.ps1 -Mode LATENCY
    .\scripts\invoke-rate.ps1 | Format-List
} finally {
    .\scripts\set-network-fault.ps1 -Mode NORMAL
}
```
