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

## Запуск

Из корня проекта:

```powershell
docker compose up -d
docker compose ps
.\mvnw.cmd clean '-DskipTests' install
Invoke-RestMethod http://localhost:8085/realms/course/.well-known/openid-configuration | Select-Object issuer
Invoke-RestMethod http://localhost:8474/proxies/rates -UserAgent 'currency-exchange-lab08'
```

В четырёх отдельных терминалах запустите сервисы:

```powershell
.\mvnw.cmd -pl rates-service spring-boot:run
.\mvnw.cmd -pl exchange-service spring-boot:run
.\mvnw.cmd -pl gateway-service spring-boot:run
.\mvnw.cmd -pl audit-service spring-boot:run
```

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