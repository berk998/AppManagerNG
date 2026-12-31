# Входящие репорты: 31.12.2026 (4PDA + GitHub)

Локальный учёт, чтобы замечания из личек, темы и апстрима не терялись. Ответы на 4PDA/GitHub и публикация — только по явной команде пользователя; ссылки на Codeberg в шапку темы не добавлять.

| ID | Источник | Дата | Суть | Статус |
|---|---|---|---|---|
| B1 | 4PDA, личка `bot3.14` (mid 7065595, 06:45/06:46) | 31.12 | Краш «Работающие приложения», `Logcat.txt` 4,84 КБ: `IndexOutOfBoundsException: Inconsistency detected. Invalid view holder adapter position`, `RunningAppsActivity`, `RecyclerView` + `AutoFitGridLayoutManager`; `.17` (code 51), POCO M3 / Android 11 / root | исправлено после воспроизведения на UI: первопричина — смещение индексов DiffUtil без учёта заголовка/плейсхолдера + смена фильтра без уведомления; проверено на устройстве |
| B2 | 4PDA, тема 1131412, `SILVER-SONIC` (`146746766`, 09:54) | 31.12 | «С чем это связано» + скриншот: «Не удалось загрузить приложения», `TimeoutException: Application list load exceeded 30 seconds` (`MainViewModel.APPLICATION_LIST_LOAD_TIMEOUT_MS`) | исправлено локально (90 с холодный / 45 с обновление, отмена таймера), ждёт проверки |
| B3 | 4PDA, тема 1131412, `Rezover` (`146745354`, 04:41) | 31.12 | Android TV / D-Pad: (1) на HARTENS HTY-32H06B-VZ-M, YaOS Android 11 не открывается «Файлы»; (2) на SaluteTV Android 9 наложение файлов в двухпанельном режиме; (3) «Назад» поднимает только левую панель, нет «..» вверху каждой панели | п. 2–3 исправлены локально, п. 1 ждёт отчёт поддержки с ТВ |
| B4 | 4PDA, тема 1131412, `Rezover` (`146703607`, 28.12) | 28.12 | `.17` на Pixel 7 (A14) и P30 Lite (A10): пропадают breadcrumbs и выделение текущей папки в «Лаборатория → Файлы»; «Две панели» включается со 2-го нажатия; обрезка имён в X-plore/дереве (просит marquee); кнопка невидимых символов в редакторе кода не срабатывает | исправлено локально, ждёт проверки |
| B5 | 4PDA, тема 1131412, `Глоубер` (`146701039`, 28.12) | 28.12 | «Активность времени выполнения (24ч)» показывает ноль; предложил встроить редактор SQLite | нули исправлены (`AppUsageStatsManager.getUsageStatsForPackage` не присваивал счётчики), SQLite — бэклог |
| B6 | 4PDA, тема 1131412, `Rezover` (`146692018`, 27.12) | 27.12 | Просьба добавить ссылки на Codeberg в шапку и перенести заявки | отклонено 28.12 по правилам темы, не выполнять |
| B7 | GitHub, апстрим `SysAdminDoc/AppManagerNG` `#173`, `#190` | 29.12 | `#173` (vincentlyue): бесконечный спиннер в `App Usage` (No-root, Redmi K70 / HyperOS / A14); `#190` (wrn491): `crash report` без деталей | наблюдение (апстрим) |
| B8 | GitHub, апстрим `#31`, `#30`, `#186`, `#187` | 24–28.12 | Переводы, IzzyOnDroid/F-Droid, `.apks` MIME на A17, `Local Sync` Error 7 на A17 (репорт от сборки форка `.15`) | наблюдение (апстрим, ответов не требуется) |

Логи и скриншоты:
- `/sdcard/Download/4pda/Logcat.txt` (B1)
- `/sdcard/Download/4pda/Screenshot_2026-12-31-10-51-08-393_io.github.verz097.AppManagerNG-edit.jpg` (B2)

## Батч 31.12 (локально, без публикации)
- `AutoFitGridLayoutManager` (`libcore/ui`): пересчёт `spanCount` в `onMeasure`, учёт изменения ширины панели, `setAutoFit(false)` для одной колонки в дереве; `AdapterUtils.calculateDiff` вынесен из `notifyDataSetChanged`.
- `RunningAppsAdapter` / `RunningAppsViewModel`: коалесцинг двух LiveData-потоков в одно обновление адаптера на главном потоке, генерация для отбрасывания устаревших результатов, синхронизация `mProcessList`; после воспроизведения краша на UI добавлены `ProcessListDiffCallback` со смещением +1 на строку заголовка, полный `notifyDataSetChanged()` при структурных переходах (пусто↔непусто, смена фильтра) и `onFilterStateChanged()` из `RunningAppsActivity`, плюс plain-JUnit `RunningAppsAdapterDiffTest`.
- `MainViewModel` / `ThreadUtils`: адаптивный таймаут (90 с холодный / 45 с обновление) и отмена отложенного Runnable при завершении/очистке; новая проверка `applicationListLoadTimeoutMs`.
- `FmActivity` / `FmFragment` / `FmTreeAdapter` / `fragment_fm.xml`: `toggleDualPane()` по фактическому состоянию, `executePendingTransactions()` при удалении панели, одна колонка в дереве, observer breadcrumbs для `onItemRangeRemoved`/payload, фокус панели для Back и кнопка «Вверх» в каждой панели, marquee только для активного узла дерева.
- `CodeEditorFragment` + строки RU/EN: пункт «Показывать непечатные символы» включает и бейджи скрытого Юникода, и отрисовку пробелов/табов/переводов строк Sora.
- `AppUsageStatsManager.getUsageStatsForPackage`: присваиваются `timesOpened`, `lastUsageTime`, `screenTime`, `mobileData`, `wifiData`.

Итог проверки: локальные plain-JUnit тесты PASS (8/8), `amng-local-build :app:assembleFlossDebug` PASS, APK установлен на устройство, но UI-смоук `amng-verify` не выполнен из-за заблокированного экрана (нужно разблокировать и повторить). Один пуш `a032c238..4eec935b` в `github-ci main`, **один** CI run `52939054525` → `success` (`:app:testFlossDebugUnitTest`, 10m45s), анонимный HTTP 200. Повторных запусков, dispatch, force-push, ответов на 4PDA/GitHub не было.
