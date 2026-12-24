# Первый запуск Vanessa в OneQA на Windows

Начните с тестового проекта и демонстрационного отчёта. Это позволит отдельно
проверить OneQA, а затем подключить 1С. Команды ниже выполняются в PowerShell
из корня репозитория. Агенту нужен Python 3.10 или новее. Для демонстрации
устанавливать 1С, Allure CLI и сервис ИИ не требуется.

<a id="ci-windows"></a>
## Автоматическая проверка на Windows без 1С

Для повтора CI нужны PowerShell 7.3+, JDK 21, Maven, Python, PostgreSQL 17,
Chrome и совместимый ChromeDriver. Скачайте [Keycloak 26.8.4 ZIP](https://github.com/keycloak/keycloak/releases/download/26.8.4/keycloak-26.8.4.zip).
Исправьте пути и выполните из корня проекта в PowerShell.

```powershell
$env:PGBIN = 'C:\Program Files\PostgreSQL\17\bin'
$env:CHROMEWEBDRIVER = 'C:\tools\chromedriver'
pwsh -File .\scripts\test-windows.ps1 -KeycloakZip C:\tools\keycloak-26.8.4.zip
```

Скрипт сверит SHA-256 архива, поднимет временные PostgreSQL и Keycloak
на 127.0.0.1 и запустит тесты агента и сервера. Освободите порты 55432,
18181 и 18087. Для автономного запуска заранее заполните кеш Maven.
Проверьте, что у `KeycloakLoginBrowserTest` один успешный тест и ноль
пропусков. Без `-KeycloakZip` эта проверка пропускается.
Дальнейшие шаги нужны для работы с вашим стендом.

## Вход через Keycloak на стенде

1. Создайте публичный OIDC-клиент `oneqa-browser` в realm `oneqa`.
   Включите Standard Flow и PKCE S256. Отключите Client authentication,
   Implicit Flow и Direct Access Grants.
2. Укажите точный адрес страницы для входа и выхода в Valid redirect URIs
   и Valid post logout redirect URIs, например `https://qa.example.internal/runs/index.html`.
   В Web origins укажите `https://qa.example.internal`. Замените домены на свои.
3. Добавьте маппер Audience с Included Custom Audience `oneqa-api` для access token.
   Проверьте настройки в `deploy/.env` и пересоздайте контейнер сервера.

```dotenv
ONEQA_SECURITY_ISSUER=https://identity.example.internal/realms/oneqa
ONEQA_SECURITY_JWK_SET_URI=https://identity.example.internal/realms/oneqa/protocol/openid-connect/certs
ONEQA_SECURITY_AUDIENCE=oneqa-api
ONEQA_SECURITY_BROWSER_CLIENT_ID=oneqa-browser
```

Браузер и сервер должны доверять сертификату Keycloak и видеть его по внутреннему DNS.
Проверьте `/api/system/browser-login` на сервере OneQA. Ожидается `enabled: true`.
Пустой идентификатор клиента оставляет ручной ввод JWT. Вход не создаёт
пользователя и не выдаёт права. Для регистрации агента через API в шаге 2
по-прежнему потребуется пользовательский JWT.

## 1. Подготовьте проект

Понадобятся [работающий сервер](deployment.md), JWT с аудиторией OneQA и роль
OWNER или ADMIN в организации. Для создания запусков достаточно ADMIN.
Пользователь с ролью MEMBER может читать результаты и скачивать вложения.

Если база новая, администратор может создать **отдельный тестовый проект**
следующей командой в `psql` в пустой тестовой базе OneQA после миграций.
Подставьте UUID из `sub` пользователя вашего провайдера и его тестовую почту.
Сам JWT в SQL не передаётся. Этот пример предназначен для первого запуска,
существующие учётные записи он не меняет. При совпадении пользователя или
почты транзакция завершится ошибкой, выполните `ROLLBACK`.

```sql
BEGIN;
WITH new_user AS (
    INSERT INTO app_users (id, email)
    VALUES ('<UUID из sub>', 'tester@example.test') RETURNING id
), org AS (
    INSERT INTO organizations (id, name) VALUES (gen_random_uuid(), 'OneQA Lab') RETURNING id
), membership AS (
    INSERT INTO organization_memberships (organization_id, user_id, role)
    SELECT org.id, new_user.id, 'OWNER' FROM org, new_user
), team AS (
    INSERT INTO workspaces (id, organization_id, name)
    SELECT gen_random_uuid(), org.id, 'QA' FROM org RETURNING id, organization_id
)
INSERT INTO projects (id, organization_id, workspace_id, name)
SELECT gen_random_uuid(), organization_id, id, 'Vanessa Demo' FROM team
RETURNING id;
COMMIT;
```

## 2. Зарегистрируйте агента для проверки

Укажите адрес сервера и выберите проект. На удалённом сервере используйте
HTTPS. Обычный HTTP агент принимает только для локального подключения.

```powershell
$server = 'http://127.0.0.1:8080'
$jwt = Read-Host 'JWT пользователя OneQA' -AsSecureString
$headers = @{ Authorization = 'Bearer ' + [pscredential]::new('OneQA', $jwt).GetNetworkCredential().Password }
$projects = Invoke-RestMethod "$server/api/me/projects" -Headers $headers
$projects | Format-Table organization, workspace, name, role, id
$projectId = Read-Host 'ID тестового проекта из таблицы'
$project = $projects | Where-Object { $_.id -eq $projectId }
if (!$project -or $project.role -notin 'ADMIN','OWNER') { throw 'Проверьте проект и роль' }
$body = @{ name = "demo-$([guid]::NewGuid())"; capabilities = @('vanessa','windows') } | ConvertTo-Json
$agent = Invoke-RestMethod "$server/api/organizations/$($project.organizationId)/agents" `
    -Method Post -Headers $headers -ContentType 'application/json' -Body $body
Remove-Variable headers, jwt
$env:ONEQA_AGENT_TOKEN = $agent.token
$agentId = $agent.id
Remove-Variable agent
$state = Join-Path $env:LOCALAPPDATA "OneQA\agents\$agentId"
$worker = @('apps/agent/worker.py', '--url', $server, '--agent-id', $agentId,
    '--project-id', $projectId, '--state-dir', $state, '--report-format', 'allure')
```

Токен агента возвращается один раз. Для постоянной работы используйте
защищённое хранилище и отдельный закрытый каталог на каждого агента.
Не выводите токены в консоль и не сохраняйте их в репозитории. Параметр
`--project-id` задаёт фильтр клиента. Учётная запись агента относится ко
всей организации, выделите тестовую организацию для изолированных испытаний.

## 3. Проверьте цепочку без 1С

1. Откройте `/runs/index.html` на сервере. Нажмите **Sign in with Keycloak**
   и войдите под пользователем из шага 1. При ручном входе вставьте JWT
   пользователя и нажмите **Load projects**. Выберите тот же проект.
   Токен агента для входа не подходит.
2. Для демонстрации выделите пустую очередь без других активных агентов.
   Нажмите **Queue run** один раз. Появится состояние **Queued**.
3. В том же окне PowerShell запустите агент с генератором тестового отчёта.

```powershell
python @worker --upload-attachments -- python apps/agent/examples/allure_demo.py
```

Нажмите **Refresh**. Демонстрация намеренно завершается со статусом **Failed**.
Должны появиться два сценария, один успешный и один с ошибкой. В сценарии
«Сумма заказа» проверьте шаг контекста, длительность 275 мс и ошибку «Получено
90». Нажмите **Download** для проверки журнала и тестовой картинки 1×1.
Код возврата 0 у агента означает успешную доставку или отсутствие задания.
Итог самих тестов смотрите в OneQA.

## 4. Подключите реальную Vanessa Automation

Возьмите уже работающую локальную команду для **тестовой** базы. Для UI-тестов
подойдёт интерактивный сеанс Windows со всеми необходимыми клиентами 1С.
Убедитесь, что выбран один короткий сценарий и 1С закрывается после его
выполнения. Укажите пустой `КаталогВыгрузкиAllureБазовый` в отдельном профиле
VA. Этот параметр может переопределять каталог конкретного запуска.

Поставьте новое задание в очередь. Пример для локальной файловой базы
с настроенной аутентификацией Windows приведён ниже. Замените пути на свои.
Команда должна дождаться завершения тестов.

```powershell
$client = 'C:\1C\bin\1cv8.exe'
$base = 'C:\QA\TestBase'
$va = 'C:\QA\vanessa-automation-single.epf'
$params = 'C:\QA\VAParams.json'
python @worker -- $client ENTERPRISE /F $base /TestManager /Execute $va "/CStartFeaturePlayer;VAParams=$params"
```

В пакетном режиме `StartFeaturePlayer` агент передаёт переменные среды
`VANESSA_allurecreatereport=true` и `VANESSA_allurepath` с путём конкретного
запуска. Для собственного скрипта или обёртки над vrunner доступен тот же
путь в `$env:ONEQA_ALLURE_DIR`. Проверьте, что ваша версия VA пишет
`*-result.json` непосредственно в этот каталог. Если используется обёртка,
она должна возвращать код завершения программы и не запускать её в фоне.
См. [параметры запуска VA](https://github.com/Pr-Mex/vanessa-automation/blob/develop/docs/CommandSetting/CommandSetting.md)
и [параметры отчёта](https://github.com/Pr-Mex/vanessa-automation/blob/develop/docs/JsonParams/JsonParamsRU.md).

По умолчанию передаются имена вложений, текст сценариев, шаги и ошибки.
Настройте маскирование чувствительных данных в VA заранее. Для передачи самих
файлов добавьте `--upload-attachments` перед разделителем `--` после проверки
содержимого. Все участники организации с доступом к результатам смогут их скачать.

## 5. Проверьте результат

- Сопоставьте итог и число сценариев с исходными файлами в
  `$state\<runId>\allure-results`. Для проверки ошибки используйте отдельное
  тестовое задание с заранее известным неуспешным результатом.
- Если запуск остался в очереди, сверьте проект и убедитесь, что агент вызван.
  Один вызов забирает максимум одно задание. При пустой очереди команда 1С не запускается.
- Если у файла отображается **Reference only**, проверьте флаг загрузки и
  предупреждения агента. Лимиты составляют 2 МиБ на файл и 16 МиБ на запуск.
  При ответе 413 или 415 агент сохраняет ссылку и продолжает отправку результатов.
- Если сценариев нет, проверьте `launcher.log`, настройки экспорта и тайм-аут
  (по умолчанию 1800 секунд). Общий каталог старых отчётов агент не читает.
- При сбое сети после создания `delivery.json` повторите команду с теми же
  настройками. Если после прерывания остался каталог без этого файла, сначала
  проверьте процессы и фактическую работу 1С. Автоматического перезапуска нет.
- После проверки уберите токен из текущего сеанса командой
  `Remove-Item Env:ONEQA_AGENT_TOKEN` и отзовите временного агента через
  [API управления](../architecture/agent-registration.md). Учитывайте, что
  данные остаются в каталоге агента, в базе OneQA и в её резервных копиях.

Проверка с демонстрационным отчётом не подтверждает совместимость с конкретной
версией платформы, VA и клиентской конфигурацией. Отдельно проверьте их на стенде.
