# VodianoyBase — техническая справка

Подробности устройства: формат окружений, REST API, схема `_pgvc`, интроспекция, Diff Engine, офлайн-бандлы,
синхронизация, привязка окружений и тесты. Обзор, сборка и запуск — в [README](../README.md), руководство пользователя — в [MANUAL_RU.md](MANUAL_RU.md)
([MANUAL_EN.md](MANUAL_EN.md)).

История разработки: каждый шаг — отдельная ветка и Pull Request в `main`.

| Шаг | Содержание |
|---|---|
| 1 | Backend core, менеджер окружений, инициализатор `_pgvc` |
| 2 | Интроспектор схемы PostgreSQL 11+ (`pg_catalog`) |
| 3 | Diff Engine, коммиты (Mode A / Mode B) и откат |
| 4 | Офлайн SQL-бандлы, синхронизация окружений, REST |
| 5 | Веб-интерфейс (React + TypeScript) |
| 6 | Привязка существующих окружений к общей истории (baseline) |
| 7 | Интерфейс и сообщения сервера на русском и английском, лицензия Apache 2.0, окно «О проекте» |
| 8 | Удаление брошенных коммитов и веток |
| 9 | Эталонные слепки `.pgsnap.json`: экспорт, сравнение с базой заказчика, накат |
| 10 | Анализатор безопасности миграций, Dry-Run, таймауты, Pre/Post-скрипты, многошаговые миграции |
| 11 | Функции, процедуры, триггеры, ENUM, расширения, комментарии, владельцы/права/tablespace; правила игнорирования; матрица N баз |
| 12 | Справочные данные под контролем версий, экспорт схемы в Git-папку («1 объект = 1 файл»), CLI для CI/CD |
| 13 | Документация: руководства `docs/MANUAL_RU.md` / `MANUAL_EN.md`, компактный README, «📖 Руководство» в интерфейсе |
| 14 | Описание коммита, «уже утеряны» / «будут утеряны» и перевод текстов Diff Engine, Revert Commit, контекстное меню коммита |

## Окружения

Список подключений хранится в `./pgvc-environments.json` рядом с jar (файл в `.gitignore`, пароли — открытым текстом):

```json
{
  "activeEnvironmentId": "dev",
  "environments": [
    { "id": "dev", "name": "Dev", "jdbcUrl": "jdbc:postgresql://localhost:5432/app",
      "username": "postgres", "password": "...", "schemaName": "public", "colorBadge": "#22c55e" }
  ]
}
```

- `schemaName` — схема по умолчанию для подключения (`search_path`). Контроль версий отслеживает **все**
  пользовательские схемы базы.
- `colorBadge` — цвет бейджа окружения на графе.
- Для каждого окружения создаётся свой пул соединений; `JdbcTemplate` и `TransactionTemplate` кэшируются и
  пересоздаются при изменении настроек.

## REST API

| Метод | Путь | Что делает |
|---|---|---|
| GET | `/api/environments` | список окружений (без паролей) |
| GET | `/api/environments/{id}` | одно окружение |
| POST | `/api/environments` | добавить |
| PUT | `/api/environments/{id}` | изменить (без `password` — пароль сохраняется) |
| DELETE | `/api/environments/{id}` | удалить |
| POST | `/api/environments/test` | проверить несохранённые настройки (`SELECT version()`) |
| POST | `/api/environments/{id}/test` | проверить сохранённое окружение |
| GET | `/api/environments/active` | активное окружение (204, если нет) |
| PUT | `/api/environments/active` | переключить: `{"environmentId": "prod"}` |
| POST | `/api/environments/{id}/pgvc/initialize` | установить схему `_pgvc` и event triggers |
| GET | `/api/environments/{id}/pgvc/status` | состояние контроля версий |
| GET | `/api/environments/{id}/pgvc/commits` | граф коммитов и `HEAD` |
| GET | `/api/environments/{id}/pgvc/head` | текущий `HEAD` |
| GET | `/api/environments/{id}/pgvc/audit-log` | перехваченные DDL с последнего коммита |
| DELETE | `/api/environments/{id}/pgvc/audit-log[?upToId=N]` | очистить лог (целиком или до id включительно) |
| GET | `/api/environments/{id}/schema/schemas` | пользовательские схемы, доступные для контроля версий |
| GET | `/api/environments/{id}/schema/snapshot[?schemas=a,b]` | снимок схемы из `pg_catalog` (по умолчанию — все схемы) |
| GET | `/api/environments/{id}/vc/working-tree` | незакоммиченные изменения: список изменений, UP/DOWN SQL, перехваченный DDL |
| POST | `/api/environments/{id}/vc/commit` | Mode A: закоммитить working tree (`message`, `author`, `upSql`, `downSql`, `expectedHead`; `changeIndexes` и `expectedTotalChanges` — для частичного коммита) |
| POST | `/api/environments/{id}/vc/amend` | Mode A amend: `message`, `description`, `expectedHead`, `changeIndexes`, `expectedTotalChanges` — дополнить HEAD (как `git commit --amend`) |
| POST | `/api/environments/{id}/vc/execute` | Mode B: `message`, `author`, `upSql`, `downSql`, `allowDirty`, `lockTimeout`, `statementTimeout`, `preScript`, `postScript`, `dryRun` (при `dryRun: true` — отчёт `DryRunResult`, ничего не сохраняется) |
| GET | `/api/environments/{id}/vc/commits/{hash}` | коммит целиком: SQL, снимок схемы, история DDL |
| GET | `/api/environments/{id}/vc/commits/{hash}/changes` | список изменений коммита относительно родителя |
| GET | `/api/environments/{id}/vc/rollback-plan?target={hash}` | SQL жёсткого сброса к коммиту локальной истории (для другой линии — `down_sql` текущей ветки + `up_sql` целевой) |
| POST | `/api/environments/{id}/vc/rollback` | жёсткий сброс БД и HEAD к коммиту (`targetHash`, `customRollbackSql`, `allowDirty`, `skipVerification`) |
| GET | `/api/environments/{id}/vc/soft-reset-plan?target={hash}` | план переноса HEAD без изменения БД: уходящие/приходящие коммиты |
| POST | `/api/environments/{id}/vc/soft-reset` | перенести HEAD на коммит без SQL (`targetHash`, `expectedHead`) |
| GET | `/api/vc/graph` | общий граф коммитов всех окружений и `HEAD` каждого (бейджи) |
| GET | `/api/vc/compare?source=dev&target=prod` | сравнение историй и схем двух окружений |
| POST | `/api/vc/link` | привязка (baseline): `sourceEnvironmentId`, `targetEnvironmentId`, `commitHash`, `allowSchemaDifferences`, `keepTargetCommits` |
| POST | `/api/vc/push` | онлайн-накат: `sourceEnvironmentId`, `targetEnvironmentId`, `targetCommitHash`, `allowDirty`, `skipVerification` |
| GET | `/api/migrations/export?source=dev[&from=..][&to=..]` | скачать офлайн `.sql`-бандл (`Content-Disposition: attachment`) |
| GET | `/api/migrations/preview?source=dev[&from=..][&to=..]` | тот же бандл в JSON (коммиты, имя файла, SQL) |
| GET | `/api/vc/commits/{hash}/deletion-plan?mode=COMMIT\|BRANCH` | что удалит удаление коммита / ветки и что мешает |
| DELETE | `/api/vc/commits/{hash}?mode=COMMIT\|BRANCH` | удалить неиспользуемый коммит (с потомками) или брошенную ветку |
| PUT | `/api/vc/commits/{hash}` | переименовать коммит во всех окружениях: `message`, `description` (null — очистить); хеш не меняется |
| GET | `/api/vc/snapshot/export?envId=dev[&commitHash=..]` | скачать эталонный слепок `snapshot_<ветка>_<хеш>.pgsnap.json` |
| POST | `/api/vc/snapshot/compare` | `{envId, bundle, ignoreRules}` (JSON) или `multipart/form-data` (`envId`, `file`, `ignoreRules`): живая схема окружения против слепка (`ignoreRules` — разовые правила, `null` — сохранённые) |
| POST | `/api/vc/snapshot/apply` | `envId`, `upSql`, `downSql`, `author`, `message`, `sourceCommitHash`: накат и коммит |
| POST | `/api/environments/{id}/vc/analyze` | `{sql, preScript, postScript}`: анализ безопасности произвольного SQL |
| GET | `/api/about` | название, версия сборки, лицензия и её полный текст (окно «О проекте») |
| GET | `/api/settings/ignore-rules` | правила игнорирования по умолчанию (`pgvc-settings.json`) |
| PUT | `/api/settings/ignore-rules` | сохранить правила: `ignoreComments`, `ignoreTablespaces`, `ignoreOwnersAndGrants`, `ignorePartitions`, `excludedObjectPatterns` |
| GET | `/api/environments/{id}/reference-data` | таблицы окружения: отслеживается ли, PK, строки, можно ли отслеживать |
| POST | `/api/environments/{id}/reference-data` | `{table: "schema.table", author}`: отслеживать как справочник |
| DELETE | `/api/environments/{id}/reference-data?table=schema.table` | перестать отслеживать строки |
| POST | `/api/vc/working-tree/discard-plan` | `{envId, changeIndexes}`: SQL отмены незакоммиченных изменений (все или выбранные), его риск |
| POST | `/api/vc/working-tree/discard` | `envId`, `changeIndexes`, `customDownSql`, `expectedTotalChanges`, `skipVerification`, `lockTimeout`, `statementTimeout`: отменить (сброс к HEAD) |
| POST | `/api/vc/working-tree/clear-log?envId=` | только очистить `_pgvc.ddl_audit_log` |
| POST | `/api/vc/git-export` | `envId`, `commitHash` (пусто — HEAD), `targetPath` (пусто — `.zip`), `includeMigrations` |
| POST | `/api/vc/matrix/compare` | матрица N баз: `envIds`, `snapshots` (`[{name, bundle}]`), `baseline` (`env:<id>` / `snapshot:<n>`), `ignoreRules` |

Контроллеры: `EnvironmentController` (окружения), `VcController` (`_pgvc`, схема, коммиты, откат, граф, сравнение,
push), `MigrationExportController` (офлайн-бандлы).

Пример:

```bash
curl -X POST localhost:8765/api/environments -H 'Content-Type: application/json' \
  -d '{"name":"Dev","jdbcUrl":"jdbc:postgresql://localhost:5432/app","username":"postgres","password":"secret"}'
curl -X POST localhost:8765/api/environments/dev/test
curl -X POST localhost:8765/api/environments/dev/pgvc/initialize
```

## Схема `_pgvc`

`POST .../pgvc/initialize` выполняет `src/main/resources/db/pgvc-install.sql` в одной транзакции (идемпотентно,
нужен `SUPERUSER`):

- таблицы `_pgvc.commits`, `_pgvc.refs`, `_pgvc.ddl_audit_log`;
- функции `_pgvc.fn_log_ddl_end()` и `_pgvc.fn_log_sql_drop()`;
- `EVENT TRIGGER pgvc_ddl_trigger ON ddl_command_end` и `EVENT TRIGGER pgvc_drop_trigger ON sql_drop`.

Триггеры не логируют изменения в самой схеме `_pgvc`, во временных (`pg_temp%`) и TOAST-схемах. Функции объявлены
`SECURITY DEFINER`: DDL обычных разработчиков (не суперпользователей) логируется, а не падает с
«permission denied», и в `db_user` записывается реальный пользователь (`session_user`).

## Интроспекция схемы (Шаг 2)

`PostgresSchemaIntrospector` читает живую схему только из `pg_catalog` (`information_schema` не видит партиций и OID)
и собирает `DatabaseSnapshot` (пакет `model.schema`). Каждый запрос лежит отдельным файлом в
`src/main/resources/db/introspection/`:

| Файл | Что читает |
|---|---|
| `schemas.sql` | пользовательские схемы (без системных, временных, схем расширений и `_pgvc`) |
| `tables.sql` | таблицы `relkind IN ('r','p')`: `oid`, `pg_get_partkeydef`, родитель через `pg_inherits`, границы `pg_get_expr(relpartbound)` |
| `columns.sql` | `pg_attribute` (`attnum > 0 AND NOT attisdropped`): `format_type`, `DEFAULT` через `pg_get_expr(adbin)`, identity, generated (PG12+), collation |
| `constraints.sql` | PK / FK / UNIQUE / CHECK / EXCLUDE через `pg_get_constraintdef`; унаследованные партициями пропускаются |
| `indexes.sql` | `pg_index` (`relkind IN ('i','I')`) без индексов PK/UNIQUE/EXCLUDE (`conindid`) и без автоматически привязанных индексов партиций |
| `sequences.sql` | `pg_sequence`: параметры и колонка-владелец; последовательности identity-колонок пропускаются |
| `views.sql`, `view-dependencies.sql` | обычные и materialized view, `pg_get_viewdef`, зависимости от таблиц и колонок |
| `functions.sql` | `pg_proc` (`prokind` f / p / w, агрегаты пропускаются): `pg_get_functiondef`, перегрузки через `pg_get_function_identity_arguments`, `pg_get_function_result` |
| `triggers.sql` | `pg_trigger` с `NOT tgisinternal`, `pg_get_triggerdef(oid, true)`, `tgenabled`, функция триггера; на PG13+ клоны в партициях (`tgparentid <> 0`) пропускаются |
| `enums.sql` | `pg_type` (`typtype = 'e'`) и метки `pg_enum` в порядке `enumsortorder` |
| `extensions.sql` | `pg_extension` (кроме `plpgsql`): имя, схема, версия |

Комментарии (`obj_description` / `col_description`), владельцы (`pg_get_userbyid`), права (`aclexplode` от `relacl` /
`proacl`, а если они `NULL` — от `acldefault`; права самого владельца не хранятся) и tablespace (`reltablespace`, `0` —
tablespace базы по умолчанию) читаются теми же запросами таблиц, представлений, последовательностей и функций.
Снимок v1.6.0 имеет `formatVersion = 2`.

Особенности модели:

- Снимок охватывает **все** пользовательские схемы; ключи карт — полные имена `схема.объект`, у объектов есть `schemaName`.
- `oid` (таблицы, view, индексы, sequences, constraints) и `attnum` (колонки) сохраняются, чтобы находить переименования.
- `signature` — хеш каталожного представления объекта, который не меняется при переименовании таблиц и колонок:
  по нему видно, изменился ли объект на самом деле. У view подпись строится из `ev_action::text` правила rewrite,
  а её текст зависит от версии PostgreSQL: после pg_upgrade подпись той же view может отличаться. Поэтому при
  различающихся подписях `viewChanged` дополнительно сравнивает определения (см. `ViewDefinitionComparator` ниже).
- Все запросы выполняются в одной read-only транзакции `REPEATABLE READ` (согласованный снимок). Если транзакция
  на окружении уже открыта, интроспектор присоединяется к ней и видит незакоммиченный DDL.

## Diff Engine и коммиты (Шаг 3)

`SchemaDiffEngine` сравнивает снимок `HEAD` с живой схемой и возвращает `SchemaDiffResult`: список `ChangeItem`
(`ADDED` / `MODIFIED` / `RENAMED` / `DELETED` для `SCHEMA`, `TABLE`, `PARTITION`, `COLUMN`, `CONSTRAINT`, `INDEX`,
`VIEW`, `SEQUENCE`) и полные скрипты `upSql` / `downSql`.

- **Переименования и перенос в другую схему.** Таблица, view, sequence, индекс или constraint с тем же `oid`, но
  другим именем / схемой — это `ALTER ... RENAME` / `ALTER ... SET SCHEMA`, а не удаление + создание; колонка с тем
  же `attnum` — `RENAME COLUMN`. После переименования таблицы сравниваются её колонки, ограничения и индексы. OID
  сравниваются только между снимками одной базы.
- **Перенос между окружениями / по именам.** Когда OID сравнивать нельзя (разные базы или снимок записан в другом
  окружении), оставшиеся таблицы, view и sequence сопоставляются по имени без схемы, если оно однозначно с обеих
  сторон. Для таблиц дополнительно совпадают вид (обычная / партиционированная / партиция) и имена и типы колонок; для
  sequence — таблица-владелец (по простому имени) и колонка; число одноимённых кандидатов сужается по совпадению
  владельца. Такой перенос даёт `ALTER ... SET SCHEMA`, а не `DROP` + `CREATE`. Для sequence простое имя — резерв и
  внутри одной базы, если OID изменился (миграция пересоздала sequence в новой схеме); наличие или отсутствие
  `OWNED BY` сопоставлению не мешает. Sequence, принадлежащая колонке переносимой таблицы, уезжает вместе с ней
  автоматически: отдельный `ALTER SEQUENCE ... SET SCHEMA` не выдаётся (PostgreSQL такой перенос запрещает).
- **Партиции.** Новая партиционированная таблица — `CREATE TABLE ... PARTITION BY <ключ>`, новая партиция —
  `CREATE TABLE child PARTITION OF parent <границы>` (родители раньше детей); смена границ — `DETACH` + `ATTACH`.
  Индекс партиционированной таблицы создаётся без `ON ONLY`, чтобы он появился и на всех партициях.
  **Смена секционирования** (обычная ↔ партиционированная таблица, другой ключ) — пересоздание таблицы с сохранением
  строк (v1.8.1, см. «Исправления v1.8.1»).
- **Порядок DDL.** View (и materialized view), которые читают меняющуюся или удаляемую колонку / таблицу, в том числе
  через другие view, удаляются в начале скрипта (`DROP VIEW IF EXISTS`, сначала зависимые) и создаются в конце
  (`CREATE OR REPLACE VIEW`, сначала те, от кого зависят); индексы materialized view восстанавливаются. Зависимости
  берутся из `pg_depend` с точностью до колонки, поэтому добавление колонки или индекса view не пересоздаёт.
  FK удаляются раньше таблиц и добавляются после остальных ограничений.
- **UP/DOWN каждого изменения.** У каждого `ChangeItem` свои `upSql` и `downSql` (обратное изменение получено
  сравнением в обратную сторону). Выполнять нужно полные `upSql` / `downSql` результата — в них правильный порядок.

`VersionControlService`:

- `getWorkingTreeStatus` — изменения с последнего коммита и перехваченный триггерами DDL.
- `commitWorkingTree` (Mode A) — сохраняет коммит с `upSql` / `downSql` из запроса (пользователь мог их поправить;
  пустые заменяются сгенерированными) и снимком живой схемы, сдвигает `HEAD`, очищает `ddl_audit_log`.
  Если передан `expectedHead`, а `HEAD` уже другой, коммит отклоняется. Для частичного коммита (`changeIndexes`
  непустой и меньше числа изменений) снимок собирается в памяти: `PartialCommitSnapshotBuilder.build` берёт живую
  схему и для каждого невыбранного изменения возвращает объект к состоянию из HEAD по снимкам и списку изменений.
  SQL не выполняется, блокировки таблиц не берутся, `lock_timeout` не применяется: частичный коммит не ждёт занятые
  таблицы и не проверяет живые данные по невыбранным изменениям. Коммит получает этот снимок и заново построенные
  UP / DOWN SQL сравнением `HEAD → снимок`; невыбранные изменения остаются в Working Tree
  (`CommitResult.remainingChanges`), журнал DDL не очищается. `expectedTotalChanges` защищает выбор от устаревшего
  списка изменений.
- `executeAndCommitSql` (Mode B) — в одной транзакции выполняет `upSql`, снимает новую схему, строит `downSql`
  (если не передан), сохраняет коммит. Любая ошибка — полный откат. `BEGIN/COMMIT` внутри SQL запрещены. Если в базе
  есть незакоммиченные изменения, миграция не выполняется (или включает их при `allowDirty`).
- `rollbackToCommit` — жёсткий сброс к коммиту из локальной истории (`git reset --hard`): для предка в одной
  транзакции выполняет `down_sql` коммитов после целевого (от новых к старым), для коммита с другой линии — сначала
  `down_sql` текущей ветки до общего предка, затем `up_sql` коммитов целевой линии (от старых к новым), либо
  `customRollbackSql`. **Проверяет, что схема совпала со снимком целевого коммита**, сдвигает `HEAD`, очищает лог.
  При ошибке или расхождении ничего не меняется. Коммиты обеих линий остаются в истории.

Хеш коммита — SHA-256 от родителя, автора, сообщения, времени, SQL и снимка схемы; вычисляется один раз при
создании коммита. Переименование меняет `message`/`description` в `_pgvc.commits`, но не пересчитывает хеш: он
остаётся стабильным идентификатором для `parent_hash`, `_pgvc.refs`, импорта и офлайн-бандлов.

## Офлайн-бандлы и синхронизация окружений (Шаг 4)

**Офлайн-бандл** (`OfflineMigrationService.generateOfflineSqlScript(source, from, to)`) — один `.sql` файл для
площадок без сетевого доступа. Содержит коммиты после `from` (не включая; без `from` — с самого начала) до `to`
(включая; без `to` — до `HEAD` источника). Всё внутри `BEGIN; ... COMMIT;`:

1. создаёт схему `_pgvc` и её таблицы, если их нет (event triggers — только если скрипт выполняет суперпользователь,
   иначе выводится `NOTICE`, остальное применяется);
2. блок `DO $$ ... $$` проверяет `HEAD` целевой базы: он должен быть равен `from` (или история пуста, если `from` не
   задан), иначе `RAISE EXCEPTION 'Migration mismatch: expected HEAD %, but found %'`; повторное применение даёт
   `Migration already applied`;
3. выполняет `up_sql` коммитов по порядку;
4. записывает коммиты (`schema_snapshot`, `up_sql`, `down_sql` — в dollar-quoting, без ручного экранирования) и
   сдвигает `HEAD` на `to`.

При любой ошибке ничего не применяется. Применение: `psql -v ON_ERROR_STOP=1 -d <db> -f <файл>` или DBeaver.

**Онлайн-синхронизация** (`VersionControlService`):

- `compareEnvironments(source, target)` — отношение историй (`SAME`, `TARGET_BEHIND`, `TARGET_AHEAD`, `DIVERGED`,
  `TARGET_EMPTY`, `TARGET_NOT_INITIALIZED`), общий предок, коммиты для наката, есть ли на цели незакоммиченные
  изменения, и diff живой схемы цели со схемой `HEAD` источника.
- `pushCommitsToEnvironment(source, target, commit)` — в одной транзакции цели выполняет недостающие `up_sql`,
  записывает коммиты с теми же хешами, сдвигает `HEAD` и проверяет, что схема цели совпала со снимком последнего
  коммита. При необходимости сначала устанавливает `_pgvc`. Откажет, если цель впереди или истории разошлись, или если
  на цели есть незакоммиченные изменения (можно разрешить).
- `getGlobalGraph()` — коммиты всех окружений в одном графе с `HEAD` каждого окружения.

## Привязка существующего окружения (Шаг 6)

Обычная ситуация: Dev, Stage и Prod уже существуют с одинаковой схемой. Если закоммитить каждое отдельно, у них
будут разные коммиты (хеш включает автора и время), истории не связаны, и push невозможен («Diverged»). Push в
окружение без истории тоже не подходит — он выполнил бы `CREATE TABLE` для уже существующих таблиц.

Для этого есть привязка (baseline) — `linkEnvironmentToHistory`, `POST /api/vc/link`:

- `compareEnvironments` для несвязанных историй (`DIVERGED`, или у цели нет истории, но схема уже есть) ищет
  самый новый коммит источника, снимок которого совпадает с живой схемой цели (`matchingCommit`).
- Привязка в одной транзакции цели: при необходимости устанавливает `_pgvc`; проверяет, что живая схема цели совпадает
  со снимком выбранного коммита; записывает в цель коммиты источника до него (с теми же хешами); ставит `HEAD` на
  этот коммит; удаляет прежние собственные коммиты цели (можно оставить — `keepTargetCommits`); очищает лог DDL.
  **SQL миграций не выполняется.** Если схемы расходятся — ничего не меняется, в ответе список различий
  (принять их осознанно можно флагом `allowSchemaDifferences`, тогда они останутся незакоммиченными изменениями цели).
- После привязки цель просто «отстаёт» от источника, и более новые коммиты докатываются обычным push.

В UI: **Sync / Push to Env** → при несвязанных историях появляется панель **Link … to the history of …** с найденным
коммитом и кнопкой **Link to …**; после привязки окно сразу показывает коммиты для push.

## Функции, триггеры, ENUM, расширения, комментарии, права; правила игнорирования; матрица N баз (Шаг 11)

### Новые объекты в Diff Engine

| Объект | Новый | Изменён | Удалён |
|---|---|---|---|
| Функция / процедура | `CREATE OR REPLACE` (из `pg_get_functiondef`) | тело или параметры по умолчанию — `CREATE OR REPLACE`; тип результата или функция ↔ процедура — `DROP` + `CREATE` (триггеры на ней пересоздаются) | `DROP FUNCTION / PROCEDURE имя(аргументы)` |
| Триггер | `CREATE TRIGGER … EXECUTE FUNCTION` (+ `DISABLE` / `ENABLE REPLICA / ALWAYS`) | определение — `DROP TRIGGER` + `CREATE TRIGGER`; только состояние — `ALTER TABLE … ENABLE / DISABLE TRIGGER` | `DROP TRIGGER IF EXISTS … ON …` |
| ENUM | `CREATE TYPE … AS ENUM (…)` | добавленные метки — `ALTER TYPE … ADD VALUE IF NOT EXISTS 'x' AFTER 'y'`; удалённые или переставленные — предупреждение `MANUAL ACTION REQUIRED` | `DROP TYPE` |
| Расширение | `CREATE EXTENSION IF NOT EXISTS "x" WITH SCHEMA s` | версия — `ALTER EXTENSION … UPDATE TO`, схема — `SET SCHEMA` | `DROP EXTENSION IF EXISTS` |
| Комментарий | `COMMENT ON TABLE / COLUMN / VIEW / FUNCTION / TYPE … IS '…'` (кавычки удваиваются) | то же | `… IS NULL` |
| Владелец / права / tablespace | `ALTER … OWNER TO`, `GRANT`, у новой функции `REVOKE EXECUTE … FROM PUBLIC`, если его нет в эталоне; `TABLESPACE` в `CREATE TABLE` | `OWNER TO`, `GRANT` / `REVOKE` (в т. ч. `GRANT OPTION`), `SET TABLESPACE` | — |

Перегрузки функций — разные объекты: ключ `схема.имя(аргументы идентичности)`. Переименование функции, триггера и
ENUM-типа с тем же OID — `ALTER … RENAME`. `EXECUTE PROCEDURE` (так пишет PostgreSQL 11) и `EXECUTE FUNCTION`
считаются одинаковыми. Тела функций сравниваются текстом `pg_get_functiondef` без собственного имени функции.

Порядок фаз: `ALTER TYPE … ADD VALUE` (отдельным шагом вне транзакции — PostgreSQL 11 не выполняет его в
транзакции, на 12+ новая метка доступна только после `COMMIT`) → `-- pgvc:step` → `SET LOCAL check_function_bodies =
off` (если создаются функции) → схемы → расширения → удаление триггеров и view → … → ENUM-типы → последовательности →
функции → таблицы → функции, чья сигнатура использует новую таблицу → ограничения, индексы → view → триггеры →
комментарии → владельцы, права, tablespace → удаление функций, типов, расширений, схем.

У каждого `ChangeItem` теперь есть `rootType` / `rootName` — объект верхнего уровня, к которому относится изменение
(колонка, ограничение, индекс, триггер, комментарий — к своей таблице). Ими пользуются матрица и обозреватель схемы.

**Старые снимки.** Снимки v1.5.0 и раньше (`formatVersion = 1`) не содержат новых категорий. При сравнении с таким
снимком функции, триггеры, ENUM, расширения, комментарии, владельцы, права и tablespace пропускаются с обеих сторон,
поэтому после обновления Working Tree не покажет все функции как новые. Следующий коммит запишет снимок версии 2 —
дальше они сравниваются. Если на разных окружениях функции разные, проверка после push это покажет (матрица — тоже).

### Правила игнорирования (`DiffIgnoreRules`)

`ignoreComments`, `ignoreTablespaces`, `ignoreOwnersAndGrants`, `ignorePartitions`, `excludedObjectPatterns`.
По умолчанию игнорируются владельцы, права и tablespace (роли и диски на серверах обычно разные). Правила хранятся в
`pgvc-settings.json` рядом с `pgvc-environments.json` (`pgvc.settings-file`), меняются окном «Правила игнорирования»
или `PUT /api/settings/ignore-rules`.

`SnapshotFilter` применяет правила к копиям обоих снимков внутри `SchemaDiffEngine`, поэтому они действуют везде,
где сравниваются схемы: Working Tree и коммит из него, проверки «база совпадает с HEAD» перед push / откатом / привязкой
и проверка после них, сравнение окружений, слепков и матрица. Сравнение со слепком и матрица принимают разовые правила
(`ignoreRules` в запросе). Сохранённые в коммитах снимки остаются полными.

Шаблоны: glob (`%` и `*` — любые символы, `?` — один, `_` — буквально, совпадение целиком) или regex (`re:…` или
`/…/`, поиск подстроки); без учёта регистра; проверяются имя и `схема.имя`. Подходят таблицы (и их партиции),
view, последовательности (и последовательности исключённых таблиц), функции, ENUM, триггеры, индексы и расширения.
`ignorePartitions` убирает все партиции, сами партиционированные таблицы сравниваются.

### Матрица N баз

`MatrixCompareService`: каждая база (живое окружение — интроспекция параллельно, или загруженный слепок)
сравнивается с эталоном `SchemaDiffEngine.compare(база, эталон, matchByNameOnly = true, правила)`. Изменения
группируются по `rootType` / `rootName` в строки `MatrixRowDto (type, name, differs, cells)`; ячейка
`MatrixCellDto (status, differences, upSql, downSql, warnings)`:

| Статус | Значение |
|---|---|
| `IDENTICAL` | как в эталоне |
| `MODIFIED` | есть в обоих, отличается (колонки, определение, комментарий, права …) |
| `MISSING` | есть в эталоне, нет здесь |
| `EXTRA_ONLY_HERE` | есть только здесь |
| `ABSENT` | нет ни здесь, ни в эталоне (объект есть только в других базах) |
| `UNAVAILABLE` | базу не удалось прочитать (ошибка — в заголовке столбца) |

`upSql` ячейки приводит объект в этой базе к состоянию эталона. Окно «🌐 Матрица N баз»: выбор окружений,
загрузка слепков, выбор эталона, разовые правила (с кнопкой «Сохранить по умолчанию»), фильтр «Только различия»,
поиск; клик по отличающейся ячейке открывает различия, предупреждения и SQL (UP / обратный).

## Изменения v1.10.0

**Документационный выпуск; поведения и API не менялись.** Ревизия последних 26 слияний (v1.9.1–v1.9.26) показала, что
`docs/TECHNICAL.ru.md` и release notes обновлялись в каждом коммите, но README в большинстве релизов получал только
новый номер версии, а пользовательское руководство пропустило часть исправлений.

- README (RU/EN): раздел возможностей дополнен жёстким сбросом к любому локальному коммиту, переносом ветки без
  изменения БД, откатом без SQL для взаимно погашенных изменений, переименованием коммита, Amend HEAD, группировкой
  таблиц по схемам и загрузочной заглушкой, drag-select, подсветкой старого/нового SQL и сравнением с учётом
  PostgreSQL. Быстрый старт исправлен под выбор базы и схем через host / port (или JDBC URL).
- MANUAL_RU/EN: добавлены абзацы о переносах и `SET SCHEMA` (таблица, партиция, view, sequence с новым OID;
  `OWNED BY` и одноимённые sequence), о производных FK/DEFAULT при переносе, о группировке sequence/партиций,
  о сопоставлении по именам в частичном коммите при связанной истории (v1.9.18) и о сравнении view между
  PostgreSQL 14/15 и 16/17 с изменением deparser (v1.9.19). Более поздние возможности (rename, Amend, drag-select,
  diff-highlighting, schema groups, loading) уже были описаны в руководстве при их выпуске.
- Сохранены только пользовательские формулировки без новых обещаний API; записи `v1.9.x` в технической истории не
  переписывались. Версия в `pom.xml`, README, руководствах и `DocumentationModal` поднята до **1.10.0**.

## Изменения v1.9.26

**Подсветка «что было — что стало» для всех изменённых объектов.** Раньше `ChangeList` сравнивал UP/DOWN только у
`MODIFIED FUNCTION/PROCEDURE` с `CREATE OR REPLACE`. Поэтому, например, изменение комментария показывало два
почти одинаковых текста без подсветки.

- `lineDiff.ts`: `LineDiffHighlights` теперь содержит `oldInline`/`newInline` — сегменты слов для изменённых строк
  (`InlineSegment { text, changed }`). После построчного LCS `finishDiff` находит парные блоки изменённых строк
  одинаковой длины и для каждой пары считает LCS по токенам (`\p{L}\p{N}_$`, пробелы, отдельные знаки). Совпавшие
  токены остаются обычными, различающиеся подсвечиваются. Если общего в строке ничего не осталось, сегменты не
  возвращаются — достаточно заливки всей строки. Слишком большие фрагменты (>1 000 000 пар токенов) не аллоцируют
  матрицу, а помечаются целиком.
- `CodeBlock` получил `changedSegments`; в изменённой строке рендерятся вложенные `span` с
  `data-diff-segment="added|removed"` и CSS-классами `.sql-diff-inline-added` / `.sql-diff-inline-removed` (более
  яркая заливка поверх бледной заливки строки). Блоки с diff-подсветкой переносят длинные строки
  (`whitespace-pre-wrap break-words`), чтобы изменённый фрагмент длинного комментария был виден без горизонтальной
  прокрутки; обычные CodeBlock по-прежнему сохраняют `whitespace-pre`.
- `ChangeList`: `functionSqlDiff` заменён на `changeSqlDiff`. Он строит diff для любого `MODIFIED` или `RENAMED`
  изменения, у которого есть оба непустых `upSql` и `downSql` и они различаются. Таким образом подсветка
  автоматически появляется во всех местах общего `ChangeList`: рабочее дерево, вкладка «Изменения» коммита, Revert,
  Sync, отчёты о выполнении. `ADDED`/`DELETED` не сравниваются — у них нет старой или новой версии. Подсказка
  `common.diffHint` говорит и о строках, и о фрагментах.
- Серверный `diffComment` теперь пишет в `details` оба значения: `comment.changed` — `старое -> новое` (и для
  удалённого комментария показывает старое значение). Это видно в строке описания ChangeList и в `differences`
  матрицы сравнения схем; для новых ключей добавлены `diff_ru`/`diff_en` сообщения.

Проверено: `tsc --noEmit`, production-сборка Vite и Edge-сценарий на реальной БД: изменение комментария
`billing` → `finance` подсвечивает в DOWN слово `billing`, в UP — `finance`; изменение view
`WHERE amount > 0` → `WHERE amount > 10` подсвечивает только эту строку и внутри неё токены `0`/`10`; строка
описания комментария показывает оба значения. Блоки с длинной строкой комментария переносятся по ширине.

## Изменения v1.9.25

**Выбор галочек перетаскиванием (drag-to-select).** В `ChangeList` (рабочее дерево, вкладка «Изменения») галочки
строк и групп теперь можно проставлять/снимать протягиванием мыши.

- На `input[type=checkbox]` нажатие (`onPointerDown`) запоминает целевое состояние (`!checked` для строки,
  `state !== 'all'` для группы — неопределённое состояние группы тоже включает все её изменения), сразу применяет
  его через `onSelectMany` и включает режим протягивания в `dragRef`. Мышь не обязана оставаться точно на узкой
  галочке: указатель над любой частью строки или заголовка группы соответствует этой строке/группе.
- `onPointerMove` корневого списка находит под указателем ближайший `[data-select-indexes]`: у строки изменения это
  один индекс, у заголовка группы — все её `groupChanges`-индексы. Целевое состояние применяется ко всем им; повтор
  на той же строке не шлёт лишние обновления (`drag.last`). `pointerup`/`pointercancel`/уход фокуса окна очищают
  `dragRef`; компонент подписан на `window` и отписывается при размонтировании.
- `WorkingTreeInspector.toggle/selectMany` переведены на функциональное обновление `Set`, поэтому быстрые
  `pointermove` по нескольким строкам не теряют предыдущие изменения из-за устаревшего замыкания. `selectMany`
  возвращает прежний `Set`, если менять нечего.
- Клик мышью и клавиатура сохранены: `onClick` при `detail === 0` (активация с клавиатуры/скринридера) вызывает
  обычное переключение; мышиный `click` с `detail > 0` ничего не делает, потому что состояние уже изменено на
  `pointerdown`; `onChange` оставлен пустым как требование контролируемого `input`. Нативные `checked`/indeterminate
  по-прежнему управляются из `selected`; при протягивании через групповой заголовок меняются все изменения группы,
  при протягивании через отдельные строки — только они. Фильтр и сворачивание групп работают как раньше:
  обрабатываются только видимые строки под указателем.

Проверено: `tsc --noEmit`, production-сборка Vite и Edge-сценарий протягивания по нескольким строкам и групповому
заголовку (включение невыбранных, снятие с выбранных, сохранение одиночного клика и клавиатурной активации).

## Изменения v1.9.24

**Amend HEAD — дополнить последний коммит рабочего дерева.** Новый `POST /api/environments/{envId}/vc/amend`
принимает `AmendRequest(message, description, expectedHead, changeIndexes, expectedTotalChanges)` и возвращает
`CommitResult`. Сервис `VersionControlService.amendHead` внутри одной транзакции:

- проверяет `HEAD` и `expectedHead` (если сдвинулся — `commit.headMoved`), читает живой снимок и diff `HEAD → live`;
  без незакоммиченных изменений — `amend.nothing`;
- для частичного amend (`changeIndexes`) собирает `staged` тем же `PartialCommitSnapshotBuilder`, что и частичный
  коммит; `expectedTotalChanges` защищает от изменившегося списка изменений;
- считает новый снимок относительно **родителя старого HEAD** (`diff(parentSnapshot, staged,
  DiffMode.RECORDED)`), поэтому новый `up_sql`/`down_sql` покрывают и старые изменения HEAD, и добавленные;
  сообщение по умолчанию берётся из старого HEAD (в UI можно изменить), описание: `null` — оставить старым,
  пустая строка — очистить; автор сохраняется, `created_at` новый, хеш пересчитывается;
- вставляет новый `CommitRecord` с тем же `parent_hash`, переводит `HEAD` только **активного окружения** на него;
  старый HEAD остаётся в `_pgvc.commits` (брошенная ветка), другие окружения не меняются. При полном amend
  очищается журнал DDL до последней прочитанной записи, при частичном — остаётся, как у частичного коммита;
  `ddl_log_history` нового коммита объединяет историю старого HEAD и текущий журнал;
- ручные правки SQL из рабочего дерева amend не принимает: SQL всегда пересобирается по снимкам. В UI кнопка
  заблокирована, пока SQL отредактирован вручную (подсказка `amend.editedSqlBlocked`).

UI: кнопка **Amend HEAD…** в нижней панели `WorkingTreeInspector` (только при наличии `HEAD` и без ручных правок
SQL). `AmendCommitModal` загружает детали HEAD, подставляет его сообщение/описание (старое многострочное сообщение
переносит продолжение в описание), показывает предупреждение о новом хеше и старой брошенной ветке, число
добавляемых изменений (если выбрана часть — предупреждает, что войдут только они), блокирует кнопки на время
запроса и показывает отдельный тост. После успеха приложение перечитывает граф и выбирает новый коммит (или
Working Tree, если остались невыбранные изменения).

Тесты: `AmendIntegrationTest` (полный amend двух окружений с проверкой неизменного второго, частичный выбор
изменений, отсутствие изменений и сдвинутый HEAD, amend корневого коммита; проверены родитель, автор, новый
хеш, снимок, журнал DDL, сохранение старого коммита).

## Изменения v1.9.23

**Жёсткий откат пропускает взаимно погашающие SQL-операции.** Раньше `rollbackPlan` всегда склеивал `down_sql`
откатываемых коммитов и `up_sql` коммитов целевой линии, даже если итоговая схема уже совпадала с целью. Два коммита
вроде «создать таблицу» + «удалить её» давали в окне отката CREATE, DROP, предупреждение о потере данных и лишний
ввод-вывод.

- `RollbackPlan` получил `noSqlRequired`; при нём `rollbackSql` пуст. `rollbackPlan` принимает живой снимок
  (план из UI читает его через интроспектор, откат — внутри транзакции) и сравнивает его с целевым снимком тем же
  `diffEngine` + `SnapshotFilter.withoutDataUntrackedIn`, что и проверка отката.
- Одного совпадения схемы мало: `noSqlRequired` выставляется только если направленный SQL каждого коммита цепочки
  (`down_sql` для откатываемых, `up_sql` для накатываемых) после `SqlScripts.statements` + `normalize` совпадает с
  SQL, который diff генерирует из снимков его родителя и его самого (проверяются режимы `RECORDED` и `APPLIED`).
  Пользовательский или меняющий данные SQL (DML, `setval`, сторонние эффекты) поэтому не пропускается, даже если
  итоговая схема уже равна целевой. Сравнение игнорирует комментарии/форматирование, но не операторы.
- `rollbackToCommit` не вызывает `runner.execute`, если итоговый скрипт пуст; явный `customRollbackSql` при этом
  по-прежнему выполняется. Проверка «схема = снимок цели», перенос `HEAD`, очистка журнала DDL и транзакционность
  остались прежними; `RollbackResult.executedSql` пуст, если SQL не выполнялся.
- Окно отката при `noSqlRequired` показывает нейтральное сообщение «SQL не требуется» вместо жёлтого предупреждения о
  потере данных, скрывает редактор пустого скрипта и меняет подпись кнопки на «Откатить без SQL». После успеха
  показывается отдельный тост; списки коммитов, уходящих с ветки и приходящих с целевой линии, остаются.

Тесты: `cancellingCommitsRollBackByMovingHeadWithoutRunningSql` (Mode B, два коммита CREATE/DROP, `noSqlRequired`,
пустой `rollbackSql`, пустой `executedSql`, HEAD и график сохранены), `cancellingWorkingTreeCommitsAlsoSkipGeneratedRollbackSql`
(Mode A) и `cancellingSchemaStillRunsACustomDataChangingDownScript` (пользовательский DOWN с UPDATE выполняется,
данные меняются, схема проверена).

## Изменения v1.9.22

**Группировка таблиц по схемам в обозревателе.** В категории «Таблицы» плоский список заменён вложенными группами
по `schemaName`. Заголовок каждой схемы показывает количество таблиц в ней и сворачивается/разворачивается отдельно
от общей категории; состояние хранится в том же `collapsed`, но под ключом `schema:<имя схемы>`.

- Группировка строится из уже отфильтрованного списка `groups.tables`, поэтому поиск ищет по полному
  `schema.table` и показывает только схемы с найденными таблицами. Схемы сортируются по имени, таблицы внутри —
  по ключу, как раньше.
- В строках таблиц под заголовком схемы префикс `schema.` больше не дублируется; полное имя остаётся в `title`.
  «Удалённые» таблицы (`DELETED` из diff) входят в те же группы. Раскрытие колонок таблицы работает как прежде;
  отступ колонок увеличен под вложенный уровень (`ml-12`).
- Остальные категории (партиции, представления, последовательности, функции, Enum-типы, расширения) не изменились.
  Заголовки групп схем имеют `data-testid="explorer-schema-group"`.

Проверено: `tsc --noEmit`, production-сборка Vite и UI-сценарий в Edge на базе с несколькими схемами — видны
заголовки схем с количеством таблиц, строки без повторного префикса, сворачивание отдельной схемы, общий
фильтр и раскрытие колонок.

## Изменения v1.9.21

**Анимация загрузки обозревателя схемы.** Пока `useAppData` получает свежий снимок схемы, `SchemaExplorer` больше не
показывает старое содержимое или нулевые счётчики:

- `useAppData` возвращает `schemaLoading`: он истинен при первичной загрузке и полном `refresh`, при загрузке
  активного окружения (`loadActive`) и при фоновой перезагрузке после нового DDL в audit-опросе. `loadSeq` отбрасывает
  устаревшие ответы (переключение окружения во время запроса), поэтому старый запрос не сбрасывает индикатор и не
  перезаписывает новый снимок.
- `SchemaExplorer` получил проп `loading`: в шапке вместо счётчика схем крутится `Loader2` и написано «Загрузка…»
  (`explorer.loading`), список групп заменён на анимированную заглушку `ExplorerSkeleton` (`animate-pulse`) с
  названиями всех семи категорий; контейнер помечен `aria-busy`, статус — `role="status"`. После ответа показываются
  актуальные счётчики и отфильтрованные объекты; поле фильтра можно заполнять во время загрузки.
- Заодно закрыты гонки в `useAppData`: устаревший `status`/`workingTree` от предыдущего окружения больше не может
  примениться после переключения, а ошибка старого запроса не затирает состояние нового.

Проверено: `tsc --noEmit`, production-сборка Vite и UI-сценарий в Edge с искусственно задержанным ответом
`/api/environments/*/vc/working-tree` — видны вращающийся индикатор, «Загрузка…» и пульсирующие заглушки категорий,
после ответа — таблицы и счётчики.

## Изменения v1.9.20

**Переименование коммита.** В контекстном меню графа появился пункт **Переименовать коммит…**, а в панели коммита —
кнопка **Переименовать…**. Диалог `RenameCommitModal` редактирует однострочное сообщение и необязательное описание
(те же `CommitMessageFields`, что при создании коммита; старое многострочное сообщение переносит продолжение в
описание).

- `PUT /api/vc/commits/{hash}` с телом `{"message": "...", "description": "..." | null}` → `RenameCommitResult`
  (`commit` — обновлённый `CommitNode`, `environmentIds` — где обновлён коммит). `description` пустой/null очищает
  описание.
- `CommitRenameService`: находит коммит во всех доступных окружениях и обновляет его сообщение/описание в каждом —
  в отдельной транзакции под `storage.lockHistory(envId)`. Если недоступно хотя бы одно настроенное окружение,
  операция отклоняется (`commit.renameOffline`), чтобы один и тот же `hash` не получил разные сообщения; если коммит
  нигде не найден — `commit.renameNotFound`. Когда недоступное окружение снова доступно, операцию можно повторить.
- `PgVcStorageService.updateCommitMessage` меняет строку `_pgvc.commits` на месте; для старых установок без колонки
  `description` добавляет её при необходимости, как `insertCommit`.
- **Хеш не меняется** (`CommitHasher` не вызывается): это идентификатор в родительских ссылках, `_pgvc.refs`, экспортах
  и офлайн-бандлах. Граф, история и схемы баз данных не перезаписываются, потомки не пересчитываются. После успеха
  фронтенд обновляет снимок графа; `CommitInspector` перечитывает детали, когда меняется сообщение/описание.
- Пункт контекстного меню и кнопка инспектора блокируются с подсказкой, пока есть недоступные окружения
  (`commit.renameBlocked`). Авторизация и набор окружений — как у удаления коммитов: операция доступна через общий API.

Тесты: `CommitRenameIntegrationTest` на двух реальных базах — обновление сообщения/описания в обоих окружениях с
неизменным хешем, `HEAD` и родителем; запрет пустого сообщения; недоступное окружение блокирует переименование;
несуществующий коммит; очистка описания. Вся схема UI проверяется `tsc --noEmit` и UI-сценариями.

## Изменения v1.9.19

**Различия deparser представлений PG 14 и PG 17 больше не считаются изменением.** PostgreSQL 16 намеренно изменил
`pg_get_viewdef`: исчезли лишние префиксы таблиц/алиасов перед колонками. PG 14/15 печатает
`SELECT t.col FROM t`, PG 16/17 — `SELECT col FROM t`. Раньше `viewChanged` сравнивал определения по тексту и
`signature` из `ev_action::text`, поэтому после обновления или при сравнении окружений на разных мажорных версиях
одни и те же представления выглядели изменёнными и пересоздавались с другим «синтаксическим сахаром».

- Новый `ViewDefinitionComparator`: токенизирует определения, игнорирует пробелы/регистр и допускает различие
  только в необязательном квалификаторе (`t.col` ↔ `col`) в выражении. Квалификатор должен быть именем/алиасом
  отношения этого запроса; в `FROM`/`JOIN` и в именах схем квалификаторы не игнорируются. Разные квалификаторы
  (`a.id` ↔ `b.id`), другой столбец, функция или выражение остаются изменением.
- `viewChanged` сначала проверяет совпадение `signature` (быстрый путь), затем нормализованный текст; при
  различающихся `serverVersion` по разные стороны от PostgreSQL 16 применяет `ViewDefinitionComparator`. Это
  работает и для сравнения окружений (PG 14 ↔ PG 17), и для рабочего дерева после pg_upgrade, когда подпись
  rewrite-правила переписана.
- Сравнение в пределах одной версии PostgreSQL остаётся строгим. Сгенерированный SQL представления по-прежнему
  берётся из `pg_get_viewdef` сервера назначения и валиден в обеих версиях.

Тесты: `ViewDefinitionComparatorTest` (простые/составные запросы, JOIN, подзапросы, `EXTRACT`, `*`, кавычки,
негативные случаи с разными квалификаторами и схемами) и `ViewVersionDiffTest` (PG 14 ↔ PG 17, pg_upgrade с
разными signature, реальные изменения).

## Изменения v1.9.18

**Частичный коммит в связанной истории (HEAD-снимок из другой базы).** OID сравнимы только внутри одной базы одного
окружения. Если HEAD пришёл из другой базы (sync/link), номер OID живой таблицы может совпасть с OID совсем другой
таблицы в HEAD-снимке. `PartialCommitSnapshotBuilder` искал там исходное ограничение по OID такой таблицы и падал с
`Cannot restore constraint from HEAD: …`.

- Builder теперь учитывает `DatabaseSnapshot.sameDatabase(base.sourceDatabaseId, live.sourceDatabaseId)`: OID /
  attnum используются для сопоставления с HEAD только у сравнимых снимков. Для связанной истории объекты HEAD
  ищутся по имени; перенесённые в другую схему table / view / sequence (diff сопоставляет их по уникальному
  неуточнённому имени) находятся по этому имени. Fallback по OID для ограничений, индексов, триггеров и колонок также
  работает только при сравнимых OID.
- Тесты: unit `PartialCommitSnapshotBuilderTest.foreignOidCollisionDoesNotPickTheWrongHeadTable` (OID живой таблицы
  совпадает с OID чужой таблицы из HEAD) и интеграционный
  `partialCommitOnALinkedEnvironmentUsesHeadNamesAndIgnoresForeignOids` (история отправлена в Replica: изменённый FK,
  перенесённые в public таблица и sequence остаются некоммитными при частичном коммите другого изменения).

## Изменения v1.9.17

**Частичный коммит больше не выполняет SQL и не берёт блокировки.** В v1.9.16 невыбранные структурные изменения
всё ещё откатывались DOWN SQL в savepoint. Если другая сессия держала таблицу, команда упиралась в
`lock_timeout` (3 с), хотя частичный коммит только записывает выбранные изменения и не должен менять схему.

- Новый `PartialCommitSnapshotBuilder` собирает снимок частичного коммита целиком в памяти: стартует с живой схемы
  и для каждого невыбранного изменения восстанавливает состояние объекта из HEAD по снимкам и `SchemaDiffResult`
  (таблицы и партиции, колонки, ограничения, индексы, триггеры, view, sequence, функции, enum, extension, схемы,
  комментарии, права и справочные данные). Savepoint, выполнение DOWN SQL и `lock_timeout` из частичного коммита
  удалены.
- Частичный коммит больше не требует исполнимого SQL отката: невыбранными можно оставить и ручные изменения
  (например, добавленное значение ENUM). Живая схема и данные не меняются.
- Тесты: `partialCommitDoesNotTakeLocksForUnselectedStructuralChanges` (другая сессия держит ACCESS SHARE на
  невыбранной таблице), `partialCommitRevertsUnselectedFunctionViewSequenceAndEnumOnlyInTheSnapshot`,
  `partialCommitRestoresUnselectedDroppedTableAndColumnOnlyInTheSnapshot`,
  `partialCommitLeavesAnUnselectedEnumValueInTheWorkingTree`, а также прежние тесты колонок/ограничений/индексов.

## Изменения v1.9.16

**Частичный коммит не проверяет данные невыбранных изменений.** Раньше DOWN SQL всех невыбранных изменений
исполнялся в savepoint. Для невыбранного `DROP NOT NULL` это `SET NOT NULL`: при живых NULL в колонке PostgreSQL
возвращал `column ... contains null values`, и частичный коммит падал, хотя колонка в него не входила.

- В v1.9.16 метаданные невыбранных колонок, ограничений и индексов начали брать из HEAD вместо исполнения их
  DOWN SQL; структурные изменения на этом шаге всё ещё временно откатывались в savepoint.
- В v1.9.17 savepoint-подход заменён полностью сборкой снимка в памяти (см. выше).
- Тесты: `partialCommitRestoresUnselectedColumnMetadataWithoutCheckingLiveNulls` (несколько `DROP NOT NULL`, NULL в
  живых колонках, частичный коммит и последующий полный) и
  `partialCommitRestoresUnselectedConstraintsAndIndexesFromHead` (снятые CHECK и уникальный индекс при нарушающих
  данные строках).

## Изменения v1.9.15

**Горизонтальный скролл из-за верхней панели.** `TopBar` получил `flex-wrap` (`min-h-12`, высота авто при переносе):
если кнопки не помещаются по ширине, они переходят на вторую строку и больше не растягивают документ. Подписи
необязательных кнопок «Сравнить со слепком», «Матрица N баз» и «Руководство» показываются только начиная с
2100 / 2200 / 2350 px соответственно; до этого остаются иконки с `title` и `aria-label`. При 1920 px шапка снова
помещается в одну строку (было `scrollWidth` 2207 px при viewport 1920), а на более узких окнах переносится.
UI-сценарий `01b-wide-no-hscroll` разворачивает окно до 1920 px и проверяет, что
`document.documentElement.scrollWidth <= clientWidth`.

## Изменения v1.9.14

**Группировка закоммиченных изменений.** Вкладка «Изменения» в `CommitInspector` теперь передаёт список в
`ChangeList` с `grouped` по умолчанию и управляемым `collapsedGroups`: группы с более чем одним изменением
сворачиваются по заголовку, добавлены переключатель плоского/группового списка и кнопка «Свернуть всё /
Развернуть всё». Вид списка хранится в `localStorage` под ключом `pgvc.changeGrouping` и общий с Working Tree;
группировка учитывает `relatedTable` партиций и sequence. UI-сценарий `17o-commit-change-groups` проверяет группу
`customers` у закоммиченного коммита, сворачивание группы и общую кнопку.

## Изменения v1.9.13

**Частичный коммит Working Tree.** `CommitRequest` получил `changeIndexes` (позиции выбранных изменений; пусто —
все) и `expectedTotalChanges`, `CommitResult` — `remainingChanges`. При частичном коммите MODE A:

- `SchemaDiffEngine.compare` нумерует изменения в том же порядке, что и Working Tree; DOWN SQL невыбранных
  изменений выполняется в savepoint, затем `PostgresSchemaIntrospector` читает промежуточную схему и savepoint
  откатывается.
- Снимок и UP / DOWN SQL коммита строятся сравнением `HEAD → промежуточная схема`; живая схема и данные не меняются.
- Невыбранные изменения остаются в Working Tree; живой журнал DDL не очищается. Невыбранное изменение без
  исполнимого SQL отката (ручное действие) отклоняет частичный коммит.
- UI: выбранные галочками изменения уходят в частичный коммит, кнопка показывает «Закоммитить выбранные (N)», после
  успеха открывается Working Tree с оставшимися изменениями.

Тесты: `partialWorkingTreeCommitRecordsOnlyTheSelectedChanges`,
`partialCommitRefusesToLeaveAManualEnumValueUnselected` и UI-сценарий `17n-partial-commit`.

## Изменения v1.9.12

**Жёсткий сброс к любому коммиту локальной истории.** `getRollbackPlan` / `rollbackToCommit` больше не требуют,
чтобы цель была предком `HEAD`. Для коммита с другой линии `RollbackPlan` находит общего предка, перечисляет
коммиты текущей ветки к откату (`commitsToRevert`) и коммиты целевой линии к накату (`commitsToApply`, от старых к
новым); `rollbackSql` содержит `down_sql` первых и `up_sql` вторых. `RollbackResult` получил `appliedCommits`.
Проверка «схема = снимок целевого коммита», транзакционность, очистка журнала DDL и требование чистоты (либо
`allowDirty`) остались прежними. Цель ищется в локальной `_pgvc.commits` окружения.

Интерфейс: пункт «Откатить БД к этому коммиту» доступен для любого локального коммита, кроме текущего `HEAD`;
в окне показаны списки откатываемых и накатываемых коммитов. В тесте
`hardResetToAnotherLineRevertsAndAppliesCommits` проверены сценарии sibling-линии и цели впереди текущей ветки.

## Изменения v1.9.11

**Локальный soft reset ветки (git reset --soft).** Добавлены эндпоинты:

- `GET /api/environments/{envId}/vc/soft-reset-plan?target=<hash>` — план: `head`, `target`, `commitsToLeave`
  (коммиты, переставшие быть достижимыми из HEAD, от новых к старым) и `commitsToEnter` (коммиты, ставшие
  достижимыми с новой HEAD, если цель с другой локальной линии).
- `POST /api/environments/{envId}/vc/soft-reset` с `{targetHash, expectedHead}` — под advisory-lock истории
  проверяет `expectedHead` и переносит только `_pgvc.refs.HEAD` на `targetHash`. SQL не выполняется; схема, данные,
  журнал DDL и другие окружения не меняются. Цель ищется в локальной таблице `_pgvc.commits` окружения, поэтому
  вернуть ветку на прежний коммит можно тем же действием. Ушедшие из ветки коммиты не удаляются.

Интерфейс: пункт контекстного меню «Откатить ветку к этому коммиту (без изменения БД)…», окно со списками
уходящих/приходящих коммитов; после успеха открывается Working Tree. Интеграционный тест
`softResetKeepsTheDatabaseAndShowsTheChangesAsUncommitted`.

## Изменения v1.9.10

**Кнопка «Свернуть всё / Развернуть всё» для групп.** `ChangeList` получил опциональное контролируемое состояние
свёрнутых групп (`collapsedGroups` / `onCollapsedGroupsChange`); без него используется локальное состояние, как
раньше. В тулбаре `WorkingTreeInspector` рядом с переключателем группировки появилась кнопка
`toggle-all-groups`: она сворачивает или разворачивает все группы, в которых больше одного видимого изменения
(с учётом фильтра), и меняет подпись/иконку в зависимости от текущего состояния.

## Исправления v1.9.9

**Партиции в группе родительской таблицы.** ChangeItem партиции теперь получает `relatedTable` — родительскую
таблицу (из `parentTable` снимка; при переносе указывается целевая таблица). Интерфейс группирует партицию по этой
связи, поэтому `using_calculated_value_2023_01` и остальные партиции попадают в группу `using_calculated_value`,
даже если их изменение — только `ALTER TABLE ... SET SCHEMA` и в SQL нет `PARTITION OF` / `ATTACH`. Если связи нет,
остаётся прежний разбор SQL.

## Исправления v1.9.8

**Подсветка изменений в функции / процедуре.** У изменённой функции или процедуры (`MODIFIED`, оба SQL содержат
`CREATE OR REPLACE`) UP и DOWN SQL сравниваются построчно алгоритмом LCS. В UP подсвечиваются новые/изменённые
строки зелёным, в DOWN — старые красным, с подсказкой над блоками. Остальные виды изменений не сравниваются между
собой (у них UP и DOWN — разные операции), сгенерированный SQL не меняется.

## Исправления v1.9.7

**Sequence в группе своей таблицы.** У sequence-изменения появилось поле `relatedTable` — таблица-владелец
(`OWNED BY`) или таблица, чей столбец в `DEFAULT` ссылается на неё через `nextval(...)`. Ссылка строится по обоим
снимкам и при переносе таблицы указывает на её целевую версию. Интерфейс группирует sequence по этой таблице, даже
если имя sequence не содержит имя таблицы: `counter_type_id_seq` попадает в группу `counter_types`. Это только
представление списка, SQL не меняется.

## Исправления v1.9.6

**Производные изменения при переносе таблицы.** После `ALTER TABLE ... SET SCHEMA` PostgreSQL сам обновляет
зависимые метаданные; diff больше не показывает их отдельными изменениями и не генерирует для них DDL:

- внешний ключ другой таблицы, определение которого изменилось только схемой referenced-таблицы
  (`REFERENCES scada.t` → `REFERENCES mdc.t`), не считается изменением: `DROP CONSTRAINT` / `ADD CONSTRAINT` не
  выдаются, риск-бейдж не появляется. Сравниваются колонки, ссылочные колонки, `DEFERRABLE` / `NOT VALID` и
  определение после нормализации имени target;
- `DEFAULT` колонки, изменившийся только схемой/именем sequence в `nextval(...)` (перенос или переименование
  sequence), тоже не считается изменением: `SET DEFAULT` не выдаётся;
- настоящие изменения FK (другие действия `ON UPDATE` / `ON DELETE`, колонки, `NOT VALID` и т. п.) и настоящий
  новый `DEFAULT` показываются как раньше.

## Исправления v1.9.5

**Группировка изменений.** Разбор квалифицированных имён в интерфейсе (`frontend/src/lib/changeGroups.ts`) теперь
идёт по точкам с учётом кавычек, а не поиском идентификатора внутри строки. Имя таблицы, начинающееся с цифры, больше
не обрезается: заголовок группы для `integration.1c_integration` — `1c_integration`, а не `c_integration`. Для
сырых имён объектов из API сохраняется регистр; SQL-ссылки без кавычек по-прежнему приводятся к нижнему регистру.

## Исправления v1.9.4




**Перенос sequence в другую схему.** Working Tree и сравнение схем больше не показывают перенесённую sequence как
`DROP SEQUENCE` + `CREATE SEQUENCE`:

- sequence, пересозданная миграцией в новой схеме (другой OID в той же базе), распознаётся по однозначному простому
  имени;
- различие в `OWNED BY` (последовательность снята с владельца или привязана к колонке в том же переносе) не мешает
  сопоставлению: владение затем правится отдельными операторами в правильном порядке;
- несколько одноимённых sequence в разных схемах разводятся по таблице-владельцу и колонке;
- sequence, принадлежащая колонке переносимой таблицы, по-прежнему едет вместе с ней без отдельного
  `ALTER SEQUENCE ... SET SCHEMA`.

## Переименование v1.9.3

Продукт называется **VodianoyBase**: имя в интерфейсе, окне «О проекте», руководствах, сообщениях, комментариях в
сгенерированных SQL и отчётах CLI. Maven-артефакт — `com.vodianoy:VodianoyBase`, исполняемый файл —
`VodianoyBase-<версия>.jar` (и `.sha256`), главный класс — `VodianoyBaseApplication`, имя приложения Spring и
`ApplicationName` JDBC-подключений — `VodianoyBase`, frontend-пакет — `vodianoybase-ui`.

Совместимые идентификаторы сознательно не переименованы: схема `_pgvc`, `pgvc-environments.json`,
`pgvc-settings.json`, параметры `--pgvc.*`, REST-пути `/pgvc/*`, Java-пакет `com.vodianoy.pgvc` и формат
`.pgsnap.json`. Релизы до 1.9.3 и их файлы остаются как опубликованы.

## Исправления v1.9.2

**Перенос таблицы в другую схему.** При сравнении по именам (разные окружения, слепок `.pgsnap.json`, матрица,
история, пришедшая push-ем или привязкой) оставшиеся таблицы, view и sequence сопоставляются по однозначному имени
без схемы. Для таблицы должны совпадать вид (обычная / партиционированная / партиция) и имена и типы колонок, для
sequence — таблица-владелец и колонка. Вместо `DROP TABLE` + `CREATE TABLE` получается
`ALTER TABLE ... SET SCHEMA`. Sequence, принадлежащая колонке переносимой таблицы, уезжает вместе с ней: отдельный
`ALTER SEQUENCE ... SET SCHEMA` не генерируется (PostgreSQL такой перенос запрещает).

## Исправления v1.9.1

**Zero-downtime для DOWN.** `MigrationSafetyAnalyzer.annotate(diff, upSchema, downSchema)` (для Working Tree
`downSchema` — живая база) заполняет `ChangeItem.zeroDowntimeDownSql` и `downAlternatives` (`SqlAlternative`:
точный текст оператора DOWN → замена). Правила независимо от статистики размеров: `ALTER TABLE t ADD CONSTRAINT c
FOREIGN KEY / CHECK …` (одно действие, с именем, без `NOT VALID`) → `… NOT VALID;` + `-- pgvc:step` + `ALTER TABLE t
VALIDATE CONSTRAINT c;`; `CREATE [UNIQUE] INDEX` (без `CONCURRENTLY` и `ON ONLY`) → `CONCURRENTLY` отдельным шагом.
Не применяются к таблицам, которые создаёт тот же DOWN, и к партиционированным (PostgreSQL < 18 не поддерживает
`NOT VALID` FK на них, `CONCURRENTLY` — тоже); остальные шаблоны анализатора (например, `DROP INDEX CONCURRENTLY`)
сохраняются. Тот же запрет на партиционированные таблицы добавлен для UP-шаблонов FK / CHECK. В интерфейсе «⚡ Применить
в редактор» подставляет `safety.alternatives` в UP и `downAlternatives` в DOWN; кнопка «📋 Скопировать» убирает строки
`-- pgvc:step`.

**Интроспекция.** `tables.sql` считает размер по каталогу: `(relpages + relpages TOAST + Σ relpages индексов) ×
current_setting('block_size')`, строка — `PostgresSchemaIntrospector.prettySize` (как `pg_size_pretty`). Это оценка
(обновляется VACUUM / ANALYZE / CREATE INDEX), зато без `stat()` каждого файла. Запросы по-прежнему по одному на
категорию для всех схем (`n.nspname = ANY (?::text[])`), сборка — через `Map<Long, TableModel>`. `VersionControlService`
кэширует JSON снимков HEAD (LRU на 16, ключ `envId|jdbcUrl|hash` — содержимое коммита неизменно). `GET
…/vc/working-tree?includeSnapshot=true` возвращает и живой снимок (обозреватель схемы больше не читает каталог второй
раз); `WorkingTreeStatus.introspectionMs` / `durationMs` — время на сервере, интерфейс показывает «Обновлено за N мс».

**Расширения.** Разная `extversion` у расширения, которое есть с обеих сторон, — не изменение (раньше `MODIFIED` с
`ALTER EXTENSION … UPDATE TO`, а в DOWN — понижение версии, которого нет). Новое расширение — `CREATE EXTENSION IF NOT
EXISTS "ext";`, `WITH SCHEMA` — только вне public / pg_catalog. Смена схемы расширения по-прежнему `ALTER EXTENSION …
SET SCHEMA`.

**Последовательность другой схемы.** `CrossSchemaSequenceCheck` (после diff Working Tree) ищет `DEFAULT
nextval('B.seq')` у таблиц схемы A ≠ B (партиции и унаследованные колонки пропускаются; неквалифицированное имя —
схема public), если: `B.seq` нет; в A есть последовательность с тем же именем; `B.seq` `OWNED BY` одноимённой таблицы
другой схемы (след `CREATE TABLE … LIKE … INCLUDING ALL`). Глобальный генератор без владельца не отмечается.
`QuickFix(kind=CROSS_SCHEMA_SEQUENCE, objectName=схема.таблица.колонка, message, sql)` попадает в предупреждения и
`quickFixes` изменения этой таблицы / колонки (или удалённой последовательности), иначе — в `SchemaDiffResult.quickFixes`.
SQL исправления: при отсутствии своей последовательности `CREATE SEQUENCE IF NOT EXISTS A.seq AS <тип>`, `ALTER
SEQUENCE … OWNED BY`, для целых — `setval(…, max(col)+1, false)`, затем `ALTER TABLE … ALTER COLUMN … SET DEFAULT
nextval('A.seq'::regclass)`. `POST /api/environments/{envId}/vc/quick-fix` (`objectName`, `kind`, таймауты) заново
находит исправление в живой схеме и выполняет его одной транзакцией без коммита — SQL клиента не принимается.

**Окружения.** `Environment`: `host`, `port`, `databaseName`, `jdbcUrl` (строится из них, параметры старого URL
сохраняются; многохостовый URL не разбирается), `trackedSchemas` (`["ALL_USER_SCHEMAS"]` — все пользовательские
схемы, по умолчанию). Файлы старых версий читаются как есть: host / port / database разбираются из `jdbcUrl`
(`JdbcUrls`), схемы — все. `PostgresSchemaIntrospector.introspect(envId)` читает только `trackedSchemas` (несуществующая
отслеживаемая схема не ошибка), снимок HEAD ограничивается теми же схемами (`SnapshotFilter.onlySchemas`), чтобы
схема, которую перестали отслеживать, не выглядела удалённой. Обзор сервера: `POST /api/environments/discover-databases`
(`DiscoveryRequest`: `host`, `port`, `username`, `password`, `id` — сохранённый пароль, если не передан, `jdbcUrl`)
подключается к `postgres` (затем `template1`) и возвращает `pg_database` без шаблонов с комментарием и правом
CONNECT; `POST /api/environments/discover-schemas` (+ `databaseName`) — `pg_namespace` без `pg_catalog`,
`information_schema`, `pg_toast*`, `pg_temp*`, `_pgvc`, с комментарием, владельцем, числом объектов и признаком схемы
расширения. Интерфейс: режимы «Сервер» / «JDBC URL», двухпанельный выбор базы и схем, быстрый выбор схем в верхней
панели.

**Граф и список изменений.** Двойной клик по бейджу другого окружения (или по строке коммита, на котором стоит его
HEAD) вызывает `setActive` и обновление; активный бейдж — «● NAME». `lib/changeGroups.ts` группирует изменения по
базовому имени таблицы: таблицы и партиции (по `PARTITION OF`), их колонки / индексы / ограничения / триггеры /
комментарии (`rootName`), последовательности, содержащие имя таблицы, внешние ключи других таблиц (`REFERENCES`) и
view с тем же именем или читающие таблицу (`FROM` / `JOIN`). Режим хранится в `localStorage` (`pgvc.changeGrouping`).

## Версия 1.9.0 (Шаг 14)

**Описание коммита.** `_pgvc.commits.description TEXT NULL` рядом с однострочным `message`. Колонку добавляет скрипт
установки (`DO $pgvc_upgrade$ … ALTER TABLE … ADD COLUMN IF NOT EXISTS … EXCEPTION WHEN insufficient_privilege`) и,
для установок старых версий, `PgVcStorageService.insertCommit` перед первым коммитом с описанием; без прав владельца
таблицы такой коммит отклоняется (`pgvc.descriptionUpgrade`), чтение работает и без колонки (`NULL::text AS
description`). Поле есть в `CommitRecord`, `CommitNode`, `CommitDetails`, `GlobalGraph.Commit`, `CommitRequest`,
`ExecuteMigrationRequest`, `SnapshotApplyRequest`; переносится push-ем, офлайн-пакетом (колонка пишется в `INSERT`
только при непустом описании) и экспортом в Git-папку (комментарий в заголовке миграции). Хеш: описание добавляется
отдельным полем, только если оно есть, — хеши коммитов без описания не меняются.

**Потеря данных: «уже утеряны» и «будут утеряны».** `DiffMode`: `APPLIED` — изменения уже в живой базе (Working Tree,
`diff()`, сброс), `PLANNED` — скрипт, который выполнится (`compare()`, `diffAcrossEnvironments()`, dry-run, Revert,
DOWN-скрипт любой сверки), `RECORDED` — история коммита. Для удалённых таблиц / партиций / колонок `ChangeItem`
получает `dataLoss` (`ALREADY_LOST` / `WILL_BE_LOST`), `lostRows`, `lostPrettySize` (из статистики снимка), текст
`loss.details.*` и предупреждение `loss.warning.*`; SQL-комментарии `-- WARNING:` всегда описывают выполнение скрипта.
Анализатор безопасности убирает у `ALREADY_LOST` заметку «удаляется вместе со строками». Все тексты Diff Engine
(описания изменений, предупреждения) — `i18n/diff_en.properties` / `diff_ru.properties`, язык — из `Accept-Language`
запроса (`DiffTexts`, без запроса — английский).

**Revert Commit.** `GET /api/environments/{envId}/vc/revert-plan?target=` → `RevertPlan` (DOWN SQL коммита, что он
менял, `restoredObjects` — удалённые им таблицы / колонки: структура вернётся без строк, `droppedObjects` — созданные:
удалятся с данными, `conflicts` — объекты, которые меняли более поздние коммиты, анализ безопасности, `dirty`).
`POST /api/vc/revert` (`RevertRequest`: `envId`, `targetCommitHash`, `author`, `message` — по умолчанию
`Revert "<message>"`, `description`, `customRevertSql`, `allowDirty`, таймауты, `expectedHead`) выполняет SQL через
`executeAndCommitSql`: одна транзакция, новый коммит поверх `HEAD`, журнал DDL очищается; DOWN SQL нового коммита —
UP SQL обращённого (если SQL правили — по разнице схем). Коммит должен входить в историю `HEAD`.

**Контекстное меню.** `CommitContextMenu` по правому клику на коммите в графе (меню браузера подавлено на всём
графе): Revert, откат, «Создать ветку отсюда» (`CreateBranchModal`: откат активной базы к коммиту или Sync / Push до
коммита в другое окружение — именованных веток нет), слепок, .SQL коммита, копирование хэша / сообщения, удаление.
Позиционируется внутри окна, закрывается по клику мимо, Escape, прокрутке; стрелки переключают пункты. Наведение на
коммит показывает подсказку с сообщением и описанием.

## Исправления v1.8.1

**Таблица, у которой меняется секционирование.** Раньше Diff Engine писал для неё только `-- MANUAL ACTION REQUIRED`,
а остальные команды выполнял так, будто таблица уже стала другой: `ADD CONSTRAINT … PRIMARY KEY (id)` на ещё
партиционированной таблице («ограничение уникальности в секционированной таблице должно включать все секционирующие
столбцы»), `CREATE TABLE … PARTITION OF` на обычной («"events" is not partitioned»). Так падали сброс изменений,
push, откат и применение слепка. Теперь `SchemaDiffEngine.Run.planRecreations` выносит такие пары таблиц из обычного
сравнения, и для каждой (вместе с её партициями) строится одно изменение `MODIFIED` «recreated»:

| Фаза | SQL |
|---|---|
| `BACKUP_DATA` (до всех удалений) | `CREATE TEMPORARY TABLE _pgvc_copy_N AS SELECT * FROM t;` (строки партиций тоже) |
| `RELEASE_OWNERSHIP` | `ALTER SEQUENCE s OWNED BY NONE;` для serial-последовательностей таблицы — иначе `DROP TABLE` удалит их |
| `DROP_VIEW`, `DROP_FOREIGN_KEY` | view, читающие таблицу; внешние ключи других таблиц, ссылающиеся на неё |
| `DROP_TABLE` | `DROP TABLE t;` (партиции удаляются вместе с ней) |
| `CREATE_TABLE` | новая таблица и её партиции (родитель раньше детей), триггеры, комментарии, права |
| `RESTORE_DATA` | `INSERT INTO t (общие колонки) [OVERRIDING SYSTEM VALUE] SELECT … FROM pg_temp._pgvc_copy_N;`, `setval` identity-последовательностей, `DROP TABLE pg_temp._pgvc_copy_N;` |
| `ADD_CONSTRAINT` … `CREATE_VIEW` | ключи и индексы, внешние ключи других таблиц, владелец последовательности, view |

Копируются колонки с одинаковыми именами (generated — нет; при смене типа — `col::новый_тип`). Строка, которая не
подходит ни под одну новую партицию, останавливает миграцию — транзакция откатывается целиком. Временная таблица
не использует `ON COMMIT DROP`: шаг вне транзакции её не потеряет.

**PRIMARY KEY / UNIQUE партиционированной таблицы.** Определение ограничений по-прежнему берётся из
`pg_get_constraintdef` (снимки PostgreSQL всегда содержат колонки ключа секционирования), а партиции создаются только
как `PARTITION OF` — без колонок и унаследованных ограничений (`conparentid <> 0` и индексы из `pg_inherits` не
попадают в снимок). Дополнительно `addConstraint` проверяет ключ: если в PRIMARY KEY / UNIQUE партиционированной
таблицы нет колонки ключа секционирования (например, снимок правили руками), она дописывается в конец списка с
предупреждением. Пустое имя таблицы в сгенерированном SQL невозможно: имена берутся из `pg_class.relname`, а `ident`
отказывается от пустого идентификатора.

**Направление UP / DOWN.** Проверено во всех сравнениях: `compare(текущая база, эталон)` и
`diffAcrossEnvironments(живая цель, коммит источника)` дают UP, который приводит цель к эталону (`ADD COLUMN` для
недостающего), Working Tree — `diff(HEAD, живая база)`: UP записывает сделанное в базе, DOWN (и «Отменить все
изменения») возвращает к HEAD. Перевёрнуто было одно место — различия при привязке с «Привязать, даже если схемы
отличаются»: сообщение об ошибке и `LinkResult.acceptedDifferences` описывали их как «коммит → цель» (`DROP COLUMN`
для колонки, которой нет в цели). Теперь это «цель → коммит» (`ADD COLUMN`), а `GET /api/vc/link-preview?source=&target=&commit=`
(`LinkPreview`) показывает их до привязки: панель привязки в «Синхронизация / Push» выводит список и SQL, который
выполнит отмена изменений после привязки. Тесты — `DiffDirectionAndPartitionTest`,
`PartitionAndLinkDirectionIntegrationTest`.

**Правая панель Working Tree.** Вкладки на всю высоту: «📋 Изменения (N)» (фильтр по имени, по типу A / M / R / D,
чекбоксы и «Отменить выбранные»), «⬆️ UP SQL» и «⬇️ DOWN SQL» (редактор на всю панель, «Развернуть на весь экран»),
«🛡️ Безопасность и риски (N)» (блокировки, перезапись, потеря данных, «⚡ Безопасный шаблон без простоя»). Сводка
рисков — одна строка, раскрывается по клику. Форма коммита открывается кнопкой «Закоммитить изменения…» (состояние
запоминается). Ширину панели можно менять, потянув её левую границу (или стрелками на ней), двойной щелчок — ширина
по умолчанию; ширина хранится в `localStorage` (`pgvc.inspectorWidth`).

## Исправления v1.7.1

**Сброс незакоммиченных изменений (`git reset --hard HEAD`).** `VersionControlService.discardPlan` строит SQL отмены
сравнением «HEAD → живая база» (`SchemaDiffEngine.compare` нумерует изменения в том же порядке, что и Working Tree, и
хранит DOWN по операторам): для всех изменений или для выбранных (`changeIndexes`); без коммитов — относительно пустой
схемы. `discardWorkingTree` в одной транзакции выполняет этот (или отредактированный) SQL, при полном сбросе проверяет,
что схема снова равна HEAD, и очищает `_pgvc.ddl_audit_log`; при частичном удаляет из журнала только записи, которые
породил сам сброс. Если с момента просмотра Working Tree изменился (`expectedTotalChanges`), сброс отклоняется. HEAD
не двигается. В интерфейсе: «🗑️ Discard All Changes (Reset to HEAD)» и иконка «Discard / Revert Item» у каждого
изменения; в диалоге — список изменений, анализ безопасности и редактируемый SQL.

**Сопоставление объектов разных баз.** Идентичность снимка теперь `system_identifier:oid_базы@окружение`. Физические
копии кластера (pg_basebackup, один Docker-образ с готовой базой, восстановление из одного бэкапа) имеют одинаковые
`system_identifier` и OID базы: раньше их таблицы и колонки сопоставлялись по OID / attnum, и новая колонка (например,
`jsonb`) одной базы выглядела как переименование чужой колонки другой — проверка после push не проходила. Сравнения
разных окружений (`compareEnvironments`, проверка после push, привязка, поиск совпадающего коммита) явно идут только по
именам (`SchemaDiffEngine.diffAcrossEnvironments`). Снимки до v1.7.1 (без `@окружение`) сравниваются с новыми по части
базы, так что переименования внутри окружения по-прежнему распознаются.

**Загрузка `.pgsnap.json`.** Браузер читает 9223372036854775807 (MAXVALUE любой `bigint`-последовательности, например
у `bigserial`) как число с плавающей точкой и записывает обратно `9223372036854776000` — сервер отвечал «JSON parse
error: Numeric value out of range of long». Теперь интерфейс проверяет файл (`JSON.parse`), но отправляет его исходный
текст без изменений (сравнение со слепком и матрица); поля последовательностей читаются `SaturatingLongDeserializer`
(значения за границами `long` — `Long.MAX_VALUE` / `Long.MIN_VALUE`, принимаются и дробные, и строковые числа);
модели схемы и `SnapshotBundleDto` помечены `@JsonIgnoreProperties(ignoreUnknown = true)`; появился приём файла через
`multipart/form-data`: `curl -F envId=customer -F file=@snapshot.pgsnap.json localhost:8765/api/vc/snapshot/compare`.

## Справочники, экспорт в Git-папку, CLI (Шаг 12)

### Справочные данные (`Reference Data`)

Список отслеживаемых таблиц — `_pgvc.tracked_data_tables (schema_name, table_name, tracked_by, tracked_at)` в каждом
окружении (на установках до v1.7.0 таблица создаётся при первой пометке). Отслеживать можно таблицу с PRIMARY KEY и не
больше 10 000 строк (`ReferenceDataModel.MAX_ROWS`).

`PostgresSchemaIntrospector` для таких таблиц (и для `extraDataTables` — таблиц, которые отслеживает другая сторона
сравнения) читает в той же транзакции `SELECT ARRAY[col::text, …] FROM t ORDER BY pk LIMIT 10001` и кладёт в
`TableModel.referenceData`: колонки (без generated), их типы (`format_type`), PK, строки в порядке PK, число строк,
`truncated` (больше лимита — строки не хранятся и не сравниваются) и `rowsHash` — SHA-256 канонического JSON строк.

`SchemaDiffEngine` сопоставляет строки по значениям PK (`ObjectType.DATA`, корень — таблица):

- новые и изменённые — `INSERT INTO t (…) [OVERRIDING SYSTEM VALUE] VALUES ('v'::type, …) ON CONFLICT (pk) DO UPDATE
  SET c = EXCLUDED.c, …` (`DO NOTHING`, если все колонки входят в PK); значения — текст с явным приведением к типу;
- удалённые — `DELETE FROM t WHERE pk = 'v'::type;`; сначала все `DELETE`, потом `INSERT`, после всех DDL.

Правила: строки сравниваются, если они есть в состоянии «куда». Если в состоянии «откуда» их нет (новая таблица или
таблицу только что отметили), все строки — `INSERT … ON CONFLICT`, `DELETE` не бывает; поэтому сразу после пометки
Working Tree показывает «now tracked as reference data: N rows added», а коммит переносит справочник push-ем.
Если строк нет в состоянии «куда» (таблица там не отслеживается), ничего не генерируется. Поменялся PK — данные не
сравниваются (`MANUAL ACTION REQUIRED`). Проверки «база совпала с коммитом» (после отката, push, при привязке)
не учитывают строки таблиц, которые в том коммите ещё не отслеживались (`SnapshotFilter.withoutDataUntrackedIn`).
Сравнение со слепком читает строки таблиц, отслеживаемых в слепке; матрица — строки всех справочников всех баз.

### Экспорт в Git-папку (`GitDirectoryExporterService`)

`POST /api/vc/git-export`: снимок коммита (по умолчанию HEAD, без коммитов — живая схема) раскладывается по файлам;
SQL каждого объекта — это вывод Diff Engine «пустая база → объект» с сохранёнными правилами игнорирования:

```
schema/schemas.sql
schema/extensions/<extension>.sql
schema/enums/<schema>.<type>.sql
schema/sequences/<schema>.<sequence>.sql
schema/tables/<schema>.<table>.sql            колонки (по attnum), ограничения, индексы, комментарии, права
schema/views/<schema>.<view>.sql
schema/functions/<schema>.<function>.sql      все перегрузки одного имени
schema/triggers/<schema>.<table>.<trigger>.sql
schema/reference_data/<schema>.<table>.sql    INSERT … ON CONFLICT каждой строки
migrations/<NNNN>_<short hash>_<slug>.up.sql / .down.sql   цепочка коммитов до экспортируемого
```

Содержимое детерминировано (никаких дат в файлах схемы, сортировка по имени), поэтому повторный экспорт меняет только
файлы изменившихся объектов. Без `targetPath` возвращается `.zip` (записи отсортированы, время 1980-01-01 — одинаковая
схема даёт одинаковые байты). С `targetPath` — запись в существующую папку по абсолютному пути: файлы с тем же
содержимым не трогаются, сгенерированные `.sql` объектов, которых больше нет, удаляются только в папках
`schema/<вид>/` и `migrations/`; остальное (README, `.git`) не трогается, ничего не коммитится.

### CLI-режим (`CliCommandRunner`, `CliCommands`)

`java -jar VodianoyBase.jar --cli --action=…` — `VodianoyBaseApplication.main` видит `--cli`, запускает контекст без
веб-сервера и с тихими логами, `ApplicationRunner` выполняет команду, её результат — код возврата процесса.

| Команда | Что делает | Код |
|---|---|---|
| `check-drift --env=<id> [--output=drift.md]` | живая база против её HEAD (как Working Tree): список изменений, перехваченный DDL, UP SQL | `0` — совпадает, `2` — дрейф, `1` — ошибка (нет окружения, не подключиться, `_pgvc` не установлен) |
| `diff-report --env=<id> [--snapshot=<file>] [--output=<md>] [--fail-on=dangerous\|warning]` | Markdown-отчёт: что нужно изменить в базе, чтобы прийти к слепку (без `--snapshot` — незакоммиченные изменения), таблица изменений с риском, блокировкой и размером таблицы (`MigrationSafetyAnalyzer`), предупреждения, безопасные шаблоны, UP/DOWN SQL в `<details>` | `0`, `2` — изменение достигло уровня `--fail-on`, `1` — ошибка |

Пример для GitLab CI:

```yaml
schema-drift:
  image: eclipse-temurin:17-jre
  script:
    - echo "$PGVC_ENVIRONMENTS_JSON" > pgvc-environments.json
    - java -jar VodianoyBase.jar --cli --action=check-drift --env=prod --output=drift.md
  artifacts: { when: always, paths: [drift.md] }
  rules: [{ if: '$CI_PIPELINE_SOURCE == "schedule"' }]

mr-schema-report:
  image: eclipse-temurin:17-jre
  script:
    - echo "$PGVC_ENVIRONMENTS_JSON" > pgvc-environments.json
    - java -jar VodianoyBase.jar --cli --action=diff-report --env=stage --snapshot=release.pgsnap.json
        --output=pr-comment.md --fail-on=dangerous
    - 'curl -sf -X POST -H "PRIVATE-TOKEN: $GITLAB_TOKEN" --data-urlencode "body@pr-comment.md"
        "$CI_API_V4_URL/projects/$CI_PROJECT_ID/merge_requests/$CI_MERGE_REQUEST_IID/notes"'
  rules: [{ if: '$CI_PIPELINE_SOURCE == "merge_request_event"' }]
```

## Безопасность миграций и безопасное выполнение (Шаг 10)

**Статистика размеров.** `TableModel` хранит `estimatedRows` (`pg_class.reltuples`; 0, если таблица ни разу не
анализировалась), `totalSizeBytes` (`pg_total_relation_size`) и `prettySize` (`pg_size_pretty`). У
партиционированной таблицы — суммы по всем её партициям. Diff Engine эти поля не сравнивает.

**`MigrationSafetyAnalyzer`** разбирает текст команд (без полноценного парсера; `SqlScripts` понимает строки,
`$$`-тела, комментарии) и для каждой выдаёт `SafetyReport`: `riskLevel`, `lockType`, `causesTableRewrite`,
`causesDataLoss`, `longRunning`, `nonTransactional`, таблицу и её размер, `estimatedDurationHint` (грубая оценка по
размеру: сканирование ≈ 400 МБ/с, перезапись ≈ 80 МБ/с, индекс ≈ 100 МБ/с), пояснения и
`zeroDowntimeAlternativeSql` (+ `alternatives`: точные замены «команда → шаблон»). Правила риска:

- потеря данных (`DROP TABLE/COLUMN`, `TRUNCATE`, `DELETE`, сужение типа) — **DANGEROUS**;
- долгая операция (сканирование, перезапись, построение индекса) под блокировкой, мешающей записи (`SHARE` и сильнее),
  на **большой** таблице (> 100 МБ или > 100 000 строк) — **DANGEROUS**, на таблице с данными — **WARNING**;
- короткая `ACCESS EXCLUSIVE` (например, `ADD COLUMN` без перезаписи) на большой таблице — **WARNING**: сама она
  мгновенная, но в очереди за долгими запросами блокирует всё (ограничивается `lock_timeout`);
- объекты, созданные тем же скриптом, и неблокирующие операции (`VALIDATE`, `CONCURRENTLY`) — **SAFE**.

Шаблоны: `ADD CONSTRAINT … FOREIGN KEY/CHECK` → `… NOT VALID;` + шаг + `VALIDATE CONSTRAINT`; `CREATE INDEX` на таблице
с данными → `CREATE INDEX CONCURRENTLY` отдельным шагом (не для партиционированных таблиц); `PRIMARY KEY/UNIQUE` →
`CREATE UNIQUE INDEX CONCURRENTLY` + `ADD CONSTRAINT … USING INDEX`; `ADD COLUMN … NOT NULL` без DEFAULT и
`SET NOT NULL` → nullable-колонка + `CHECK (col IS NOT NULL) NOT VALID` + шаг + `VALIDATE` (+ на PG12+
`SET NOT NULL`, который использует проверенный CHECK без сканирования, и `DROP CONSTRAINT`); `DROP INDEX` на большой
таблице → `DROP INDEX CONCURRENTLY`. Анализ показывается у изменений Working Tree, при сравнении окружений и со
слепком, а для произвольного SQL — `POST …/vc/analyze`.

**Шаги.** Строка `-- pgvc:step` делит скрипт. Без маркеров и `CONCURRENTLY` миграция — одна транзакция вместе с
записью коммита, как раньше. С шагами: проверка состояния → каждый шаг в своей транзакции (`SET LOCAL lock_timeout /
statement_timeout`), шаг с `CREATE/DROP INDEX CONCURRENTLY`, `REINDEX … CONCURRENTLY`, `DETACH … CONCURRENTLY` или
`VACUUM` — по одной команде вне транзакции (`SET`/`RESET` на уровне сеанса) → запись коммита. Если шаг упал,
предыдущие остаются в базе и видны как незакоммиченные изменения (Working Tree). Pre/Post-скрипты добавляются в
начало и конец (`-- pgvc:pre-script`, `-- pgvc:post-script`) и сохраняются в `up_sql` коммита, поэтому push повторяет и
их. Push коммитов с шагами идёт коммит за коммитом (HEAD цели сдвигается после каждого); обычные коммиты — одной
транзакцией. Офлайн-бандл и откат — одна транзакция: в них `CONCURRENTLY` убирается (с пометкой в скрипте).

**Таймауты.** `pgvc.lock-timeout` (3s) и `pgvc.statement-timeout` (60s) — значения по умолчанию для Mode B, наката
слепка, отката и push; запрос может их переопределить. Значения проверяются (`3s`, `500ms`, `2min`, `0`) до
подстановки в `SET LOCAL`. Срабатывание (`55P03` / `57014`) превращается в понятное сообщение.

**Dry-Run** (`dryRun: true`): pre + up + post выполняются на реальной базе с теми же таймаутами в одной транзакции,
которая всегда откатывается (в том числе журнал DDL). Отчёт: успех или ошибка и шаг, реальное время по шагам,
изменения схемы, сгенерированный DOWN SQL, анализ безопасности; команды, которые нельзя выполнить в транзакции,
выполняются в обычной форме и перечисляются.

## Эталонные слепки и сравнение с базой заказчика (Шаг 9)

Сценарий: на рабочей базе (Dev) много коммитов, а на изолированном сервере заказчика стоит своя установка
приложения со своей базой. Сетевой связи нет, общей истории тоже.

**Файл `.pgsnap.json`** (`SnapshotBundleDto`): `formatVersion` (`"1.0"`), `exportedAt`, `sourceEnvironmentName`,
`sourceBranch` (окружение-источник: именованных веток в проекте нет, история окружения и есть ветка),
`sourceCommitHash`, `sourceCommitMessage`, `schemaSnapshot` (полный `DatabaseSnapshot`).
`GET /api/vc/snapshot/export?envId=&commitHash=` отдаёт слепок выбранного коммита; без `commitHash` — `HEAD`,
а если коммитов нет — живую схему (`sourceCommitHash = null`, имя файла `snapshot_<ветка>_live.pgsnap.json`).

**Сравнение** — `SchemaDiffEngine.compare(currentDbState, targetExternalSnapshot, matchByNameOnly = true)`:

- текущая база заказчика — исходное состояние, слепок — целевое;
- таблицы, партиции, колонки, индексы, ограничения, последовательности и представления сопоставляются **по полным
  именам** (с учётом регистра), `oid` и `attnum` игнорируются — переименований через `RENAME` в этом режиме нет;
  перенос в другую схему (`SET SCHEMA`) распознаётся по однозначному простому имени (см. «Diff Engine»);
- чего нет у заказчика — `ADDED` (`CREATE TABLE`, `ADD COLUMN`, `PARTITION OF` …); то, что есть только у заказчика, —
  `DELETED` с признаком `extraInTargetDb` (в ответе — `destructiveItems`, по умолчанию не выбраны);
- у каждого изменения есть `id`, а скрипты возвращаются ещё и пооператорно (`upStatements`/`downStatements`,
  в порядке выполнения, с `changeId`). Выбор подмножества изменений = фильтр операторов по `changeId` с сохранением
  исходного безопасного порядка (`SchemaDiffEngine.assemble`, в UI — та же функция). Индексы, ограничения и партиции
  новой таблицы входят в изменение этой таблицы.

**Накат** — `POST /api/vc/snapshot/apply`: через Mode B (`executeAndCommitSql`) в одной транзакции выполняется
проверенный пользователем `upSql`, снимается новая схема, сохраняется коммит (сообщение по умолчанию
`Sync with external snapshot [<короткий хеш>]`), сдвигается `HEAD`, очищается `ddl_audit_log`. Незакоммиченные
изменения в базе заказчика не мешают — коммит фиксирует фактическую итоговую схему; `_pgvc` устанавливается, если
её ещё нет. Любая ошибка — полный откат.

**UI:** камера в верхней панели (слепок `HEAD` активного окружения) и «Слепок .pgsnap» в инспекторе коммита;
**Сравнить со слепком** → окно «Синхронизация с внешним слепком»: зона drag-and-drop → шапка «Сравнение текущей БД …
с эталонным слепком коммита #… (ветка …)», слева изменения с галочками (лишнее у заказчика — красным, «Удаление»,
выключено), справа Monaco с UP / DOWN SQL (пересобираются при каждой галочке, можно править), внизу автор, сообщение
и «Применить выбранное и закоммитить». После наката окно сравнивает базу со слепком ещё раз.

## Удаление коммитов и веток (Шаг 8)

Откат (`rollback`) только переносит `HEAD`: коммиты после целевого остаются в истории и на графе. Ненужные коммиты
удаляет `CommitDeletionService`:

- **`COMMIT`** — выбранный коммит и все его потомки (коммит без родителя существовать не может).
- **`BRANCH`** — то же плюс более ранние коммиты брошенной ветки: вниз по родителям, пока родитель не используется
  ни одним окружением и у него нет других детей (точка ответвления остаётся).
- Удалить можно только коммиты, которые **не входят в текущую историю (`HEAD` и предки) ни одного окружения** —
  иначе ответ `409` со списком окружений; сначала нужен откат. Если какое-то окружение недоступно — тоже `409`:
  неизвестно, использует ли оно коммиты.
- Коммиты удаляются из `_pgvc.commits` всех окружений, где они записаны: каждое — в своей транзакции под блокировкой
  истории, с повторной проверкой `HEAD`. **Схема базы не меняется**, удаляется только история. Операция необратима.

В интерфейсе: инспектор коммита → **Удалить…** (неактивна с подсказкой, если коммит в чьей-то истории) → окно
с выбором «Только этот коммит» / «Всю ветку», списком удаляемых коммитов и окружений.

## Языки (Шаг 7)

**Интерфейс.** Лёгкий типизированный контекст `frontend/src/i18n/index.tsx` без внешних библиотек и два словаря
`frontend/src/i18n/en.json` и `ru.json`. TypeScript проверяет, что ключи в обоих словарях совпадают, а каждый
вызов `t('…')` ссылается на существующий ключ. Множественное число (`1 коммит / 3 коммита / 5 коммитов`) выбирается
через `Intl.PluralRules`, даты и «5 мин. назад» — через `Intl.DateTimeFormat` / `Intl.RelativeTimeFormat`.
Язык переключается кнопками `RU | EN` в верхней панели без перезагрузки и хранится в `localStorage` (`pgvc_lang`,
по умолчанию `ru`).

**Сервер.** Каждый запрос UI несёт заголовок `Accept-Language: ru|en`. Ошибки (`ApiException`) создаются по ключу
сообщения с аргументами; `GlobalExceptionHandler` рендерит их через Spring `MessageSource` из
`src/main/resources/i18n/messages_en.properties` / `messages_ru.properties` (UTF-8). Без заголовка или для других
языков — английский; `ApiException.getMessage()` всегда английский (логи, тесты). Тексты ошибок самого PostgreSQL
передаются как есть. Описания изменений и предупреждения Diff Engine (`new table`, `renamed from …`) пока только
на английском.

## Тесты

```bash
mvn test                                         # без БД: юнит-тесты и REST
PGVC_TEST_JDBC_URL=jdbc:postgresql://localhost:5432/postgres \
PGVC_TEST_USER=postgres PGVC_TEST_PASSWORD=... mvn test   # + интеграционные тесты на реальном PostgreSQL
```

Интеграционные тесты создают свои базы (`pgvc_step*`) и роль, поэтому нужен суперпользователь.
CI (`.github/workflows/build.yml`) прогоняет всё на PostgreSQL 11 и 16, проверяет типы TypeScript, запускает собранный
jar и проходит основные сценарии UI в браузере (Playwright): коммит, push, Mode B и откат.

## Центр документации (Шаг 13)

Кнопка **«📖 Руководство / 📖 Docs»** в верхней панели открывает `DocumentationModal` — руководство внутри приложения:
изолированные площадки получают только jar, без репозитория и интернета. Семь разделов (быстрый старт; Working Tree,
коммиты и ветки; откаты и сброс; слепки; офлайн-пакеты и окружения; устройство `_pgvc`; частые вопросы), текст на
языке интерфейса. Слева — навигация и поиск (все слова запроса, совпадения подсвечиваются, Enter открывает первый
результат), справа — статья с блоками «Совет / Внимание / Опасно», карточками шагов, примерами SQL и схемами
процессов. Последний открытый раздел запоминается в `localStorage` (`pgvc.docsSection`).

Текст хранится в самом компоненте (`frontend/src/components/DocumentationModal.tsx`, массивы `RU` и `EN`): строка
поддерживает `` `код` `` и `**жирный**`. Подробные руководства со схемами Mermaid — `docs/MANUAL_RU.md` и
`docs/MANUAL_EN.md`; при изменении поведения программы обновляются все три места.
