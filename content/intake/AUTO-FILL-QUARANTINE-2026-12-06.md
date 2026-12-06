# Аудит автоматического auto-fill и карантин черновых записей — 2026-12-06

## Область и проверенные refs

- Репозиторий: `valdissor1990-ui/Zakon`.
- Рабочая ветка этого PR: `content/populate-core-acts`.
- PR #9: открыт, Draft, не слит; base `feature/separate-content-database`.
- PR head SHA по GitHub: `e3d47f7897dbb7a4d6b37df4497ae702f4e2fd83`.
- Сравнение base/head: ahead 218, behind 0.
- Отдельная автоматизация работает не в ветке PR, а в `content/single-source-fill`.

## Существенная находка: черновые записи помечены approved без требуемой сверки

Проверен успешный scheduled run **47516710521** от 2026-12-05 11:52:49 UTC:
https://github.com/valdissor1990-ui/Zakon/actions/runs/47516710521

Job `auto-fill` завершился success; создан artifact `auto-fill-dist` (951233 bytes). Workflow из `.github/workflows/content-auto-fill.yml` на `main`:
- checkout-ит ветку `content/single-source-fill`;
- допускает запуск без `LEGAL_PROXY_LIST`;
- запускает `python agent/auto_fill.py ... || true`, то есть ошибка самого конвейера не обязательно делает job failed;
- коммитит `content/records` и `dist/content` в отдельную ветку;
- загружает draft artifact.

Проверен `content/records/records.json` в `content/single-source-fill` (blob SHA `8605298dd939523b99dfce845f079f47e9f2cf2f`, release `0.2.0-auto`, effective_as_of `2026-12-05`). В нём шесть документов имеют `verification_status: approved`, но каждый содержит ровно один `source_checks` со статусом `match`:
- 63-ФЗ — 54 статьи, только `advocacy_minjust_rtf`;
- Конституция — 142 статьи, только `constitution_minjust_rtf`;
- УК — 492 статьи, только `uk_minjust_docx`;
- ГПК — 486 статей, только `gpk_minjust_docx`;
- КоАП — 1004 статьи, только `koap_minjust_docx`;
- КАС — 404 статьи, только `kas_minjust_docx`.

Это не соответствует опубликованной политике `content/sources/registry.json`: минимум три различных государственных источника, отсутствие источника требует ручной проверки, несовпадение блокирует выпуск. Более того, notes в самом records.json прямо говорят о single-source policy и о том, что актуальность редакций независимо не проверена.

Следовательно, эти шесть записей нельзя считать юридически утверждёнными. Статус `approved` в автоматическом пакете — неподтверждённый и противоречит правилам реестра. Не импортировать эти записи в release и не использовать этот пакет как подтверждение завершения 63-ФЗ. Сам artifact — черновой, не публикация; факт его наличия не доказывает корректность базы.

## Состояние workflow PR

Последний успешный content push в ветке PR — run **47301446041** (SHA `b6ffd936...`):
https://github.com/valdissor1990-ui/Zakon/actions/runs/47301446041

Последний content-check для PR #9 — run **47303991987**, conclusion `action_required`, без выполнения проверочных jobs:
https://github.com/valdissor1990-ui/Zakon/actions/runs/47303991987

В списке недавних runs не обнаружен незавершённый захват в ветке PR. Успешный scheduled auto-fill на `main` — отдельный процесс и не заменяет capture-evidence в PR.

## Что делать дальше

1. Сохранить `content/single-source-fill` как карантинный источник черновых данных; не копировать его `records.json` в PR и не принимать `approved` как действительный статус.
2. Исправить автоматический процесс на его собственной ветке/отдельным согласованным PR: статусы должны оставаться `review_only`/pending, пока не выполнены source_checks согласно registry; сборщик обязан отклонять approved с одним источником; не маскировать ошибки `auto_fill.py` через `|| true` без отдельной явной обработки частичных ошибок.
3. Для 63-ФЗ получить интегрированный банк и официальную публикацию № 83-ФЗ, проверить поправки после 22.04.2024 и сопоставить полный текст. Текущие оригиналы Минюста — полезные исходники, но не закрывают требование независимой сверки и актуальности.
4. После устранения блокеров отдельно выполнить ручную проверку текста, затем records/SQLite/FTS. Конституцию и кодексы не считать завершёнными по одному DOCX/RTF Минюста.

## Изменения в этом запуске

Создан только этот аудиторский отчёт в `content/populate-core-acts`. Не менялись:
- исходные evidence-файлы;
- `content/records/records.json` в другой ветке;
- workflow/архитектура приложения;
- `main` и целевая ветка PR.

PR #9 остаётся Draft и не слит.
