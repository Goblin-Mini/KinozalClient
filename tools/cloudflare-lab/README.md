# Kinozal Cloudflare Lab

Изолированный эксперимент. Никакие файлы Android-приложения не меняются.
Цель: сравнить настоящий Chromium с Playwright Stealth и TLS-отпечаток
Chrome через curl_cffi на одних и тех же страницах.

## Windows 11

Требуется Python 3.10+.

\`\`\`powershell
cd tools/cloudflare-lab
py -m venv .venv
.\\.venv\\Scripts\\Activate.ps1
python -m pip install -r requirements.txt
python -m playwright install chromium
\`\`\`

## Этап 1 — браузер и ручной вход

\`\`\`powershell
$env:KINOZAL_BASE_URL="https://kinozal.me"
python cloudflare_probe.py browser --manual-login
\`\`\`

Откроется Chromium. Пройдите Cloudflare и авторизуйтесь обычным способом.
После этого вернитесь в консоль и нажмите Enter. Скрипт проверит my.php,
browse.php, top.php и novinki.php, сохранит профиль браузера и состояние
cookies локально в этой папке.

## Этап 2 — TLS fingerprint через curl_cffi

\`\`\`powershell
python cloudflare_probe.py curl
\`\`\`

curl_cffi использует impersonate="chrome" и, если есть сохранённое состояние
браузера, пробует cookies из него. Это диагностический эксперимент: перенос
cookies между Chromium и curl-клиентом может не сохранить сессию, а TLS
имитация сама по себе не исполняет JavaScript challenge.

## Сравнение

\`\`\`powershell
python cloudflare_probe.py both
\`\`\`

Результат — report.json. В нём нет логинов, паролей и значений cookies.
Не публикуйте browser-profile и playwright-state.json: они содержат
авторизованную сессию. Они добавлены в .gitignore.

Классификация LOGIN_REQUIRED, CLOUDFLARE_CHALLENGE_OR_BLOCK,
AUTHENTICATED_PAGE и HTTP_OK_UNVERIFIED_AUTH разделяет доступность страницы
и факт авторизации. HTTP 403 не трактуется автоматически как выход из аккаунта.

## Важно

- Не вводите пароль в консоль и не передавайте его в чат.
- Не коммитьте профиль браузера, cookies или отчёт с чувствительными URL.
- Проверки выполняются с умеренной частотой, последовательно.
- Это лабораторный инструмент, не часть приложения и не готовый обход защиты.
