# AutoDiagnostic

**Назначение:** Android-приложение для интеллектуальной диагностики автомобильных узлов по временным рядам акустических и инерциальных сигналов смартфона. **Версия документации:** 1.0. Главная инструкция исполнителю — корневой `AGENTS.md`.

## Назначение и сценарий

Приложение должно демонстрировать полный цикл: создание сеанса → получение аудио и данных датчиков → сохранение исходных сигналов и метаданных → проверка качества и предобработка → локальный инференс обученной нейронной сети → отображение предполагаемого класса, уверенности, качества записи и предупреждения.

Результат модели не является гарантированным техническим диагнозом и не заменяет осмотр специалистом.

На главном экране «Начать диагностику» открывает создание сеанса, «Автомобиль» ведёт в гараж, а «История» открывает список записей. Карточка «Последний сеанс» ведёт к его деталям. В меню «Ещё» доступны системные разрешения приложения.

После анализа вверху сеанса появляется блок «Что делать» с предполагаемым классом, иконкой и рекомендациями. Ниже доступны повторный анализ и раскрываемые «Технические детали» с качеством записи, моделью, числом анализов и исходными файлами.

Нижнее меню доступно на главной, в истории и в гараже. Машины можно перелистывать на главной. Выбранная машина определяет содержимое блока «Последний сеанс» и предварительный выбор в новом сеансе. В истории можно показать записи одной машины или всех сразу. Если последний анализ сеанса указал на возможную неисправность, её название и иконка видны на карточке.

В гараже можно открыть карточку, редактировать данные, выбрать тип кузова и перекрасить иллюстрацию. Кузов, цвет и выбранная машина сохраняются локально как настройки интерфейса. Записи автомобиля сохраняют прежнюю связь с его карточкой.

После определения одного из пяти классов неисправностей появляется блок «Что делать» с рекомендациями по обращению в сервис. Они учитывают опубликованные руководства по [индикатору Check Engine](https://www.fordservicecontent.com/Ford_Content/catalog/owner_guides/08204og3e.pdf#page=13), [приводному ремню](https://www.gates.com/content/dam/documents-library/tech-tips-bulletins/tt004-15.pdf), [риску выхлопа в салоне](https://www.cdc.gov/carbon-monoxide/about/index.html) и руководство конкретного автомобиля.

## Состав документации

| Файл | Единственная область ответственности |
|---|---|
| `README.md` | Общее описание, состав документации, запуск |
| `docs/requirements.md` | Проверяемое поведение приложения |
| `docs/architecture.md` | Логические компоненты и их взаимодействие |
| `docs/data-contracts.md` | Форматы, поля, единицы, временные метки и версии |
| `docs/dataset-plan.md` | Датасет, разметка, разделение выборок, обучение и оценка |
| `docs/roadmap.md` | Последовательность этапов и критерии перехода |
| [`docs/mvp-report.md`](docs/mvp-report.md) | Итоговая проверка, запуск и ограничения MVP |

## Роль Devin

Работает один Devin без субагентов. Он последовательно выполняет роли системного аналитика, архитектора, Android-разработчика, инженера обработки сигналов, ML-инженера и тестировщика. Перед задачей он читает `AGENTS.md`, профильный документ и актуальный код.

## Используемый стек

- Android: Kotlin, Android Studio, Jetpack Compose, AndroidX ViewModel, Coroutines/Flow, AudioRecord, SensorManager, Room, внутреннее хранилище.
- Подготовка данных и обучение: Python, PyTorch и NumPy.
- Локальный инференс Android: LiteRT 1.4.2 на CPU.

Обучение выполняется в Python-среде. Android загружает модель из APK и выполняет инференс на устройстве.

## Запуск

Команды применимы только после создания соответствующих файлов проекта и Gradle Wrapper.

Windows:
```bat
gradlew.bat assembleDebug
```

Linux/macOS:
```bash
./gradlew assembleDebug
```

Для локальной релизной сборки с пилотом 3.0 выполните из корня проекта:

```powershell
.\gradlew.bat '-Pandroid.overridePathCheck=true' '-PacousticModelDir=ml/data/fault_expansion_v1/six_class/android' :app:assembleRelease
```

Gradle сохраняет неподписанный APK в `app/build/outputs/apk/release`. Перед установкой подпишите его локальным ключом через Android Studio или `apksigner`. Для обновления уже установленной копии используйте тот же ключ подписи.

Локальная проверка записей и разметки выполняется из корня проекта. Утилите требуется Python 3.10 или новее и его стандартная библиотека.

```bash
python -m ml.prepare_dataset ml/data/raw
python -m unittest discover -s ml/tests -p "test_prepare*.py"
```

Формат разметки, запуск предобработки и статус датасета описаны в [плане подготовки датасета](docs/dataset-plan.md#14-локальная-утилита-подготовки).

Для акустического эксперимента на опубликованном наборе KweriMoto используется отдельная команда. `ml/data/kwerimoto_raw` содержит исходный манифест и WAV этой версии источника. У готового набора в `ml/data/kwerimoto_prepared` есть `report.json` с путями к преобразованным сигналам, классами и статистикой.

```bash
python -m ml.prepare_audio_dataset ml/data/kwerimoto_raw
```

Получение копии и условия применения описаны в [разделе об акустической выборке](docs/dataset-plan.md#16-акустическая-выборка-kwerimoto).

### Акустическая модель

Эксперимент использует Python, NumPy и PyTorch. Запускайте команды из корня проекта и укажите новую папку для каждого обучения.

```powershell
python -m ml.train_audio_model ml/data/kwerimoto_prepared ml/data/kwerimoto_audio_run
python -m ml.audio_model ml/data/kwerimoto_audio_run/model.pt путь_к_записи.wav
python -m unittest discover -s ml/tests
```

Для экспорта в Windows используйте дополнительные пакеты схемы TFLite и настольного LiteRT.

```powershell
python -m pip install --no-deps --target ml/data/model_tools flatbuffers==25.12.19 tflite==2.18.0 ai-edge-litert==2.4.1
$env:PYTHONPATH = 'ml/data/model_tools'
python -m ml.export_audio_model ml/data/kwerimoto_audio_run
```

Команда сохраняет `android/model.tflite` и `android/manifest.json` после проверки выходов на отложенных записях. Результаты эксперимента, ограничения и требования к входу описаны в [плане датасета](docs/dataset-plan.md#17-акустическая-модель-и-экспорт).

### Локальный анализ в Android

Gradle берёт экспорт из `ml/data/kwerimoto_audio_v1_final/android` и включает модель с манифестом в APK. Для другого прогона укажите папку через `-PacousticModelDir=путь_к_экспорту`. На компьютере с кириллицей в пути добавьте параметр `-Pandroid.overridePathCheck=true` к команде сборки. Если экспорт отсутствует, приложение собирается, а анализ сохранит статус «Модель недоступна».

Создайте автомобиль и сеанс, запишите сигналы, завершите запись и нажмите **Анализировать звук**. Результат появляется в самом сеансе. Модель работает на CPU без подключения к сети. Оценка модели, качество записи и причина отказа доступны в «Технических деталях».

Для проверки совпадения Python и Android подготовьте локальные тестовые файлы. FFmpeg используется только в этой проверке для создания копий реального WAV на 44,1 и 48 кГц.

```powershell
python -m ml.prepare_android_parity ml/data/kwerimoto_raw ml/data/kwerimoto_prepared ml/data/kwerimoto_audio_v1_final/model.pt ml/data/android_parity_inputs
.\gradlew.bat '-Pandroid.overridePathCheck=true' :app:connectedDebugAndroidTest
```

WAV для сравнения и эталонные выходы попадают в тестовый APK. В основной APK из ML-артефактов входят модель и манифест.

Для локальной сборки с четырёхклассовой моделью `2.0-experimental` экспортируйте обученный прогон Rashmi и явно укажите его папку. По умолчанию Gradle выбирает двухклассовую модель. Подготовка данных и результаты приведены в [описании эксперимента](docs/dataset-plan.md#21-четырёхклассовый-эксперимент-rashmi).

```powershell
$env:PYTHONPATH = 'ml/data/model_tools'
python -m ml.export_audio_model ml/data/rashmi_audio_v1
python -m ml.prepare_android_parity ml/data/rashmi_raw ml/data/rashmi_prepared_v1 ml/data/rashmi_audio_v1/model.pt ml/data/rashmi_android_parity_inputs --from-prepared
.\gradlew.bat '-Pandroid.overridePathCheck=true' '-PacousticModelDir=ml/data/rashmi_audio_v1/android' '-PacousticParityDir=ml/data/rashmi_android_parity_inputs' :app:assembleDebug :app:assembleDebugAndroidTest
```

Пилот `3.0-pilot` включает три предыдущих вида неисправностей, подсос воздуха во впуске, утечку выхлопа и отдельный класс штатной работы. Сеанс оценивается по трём секундным окнам с отдельной проверкой качества каждого окна. Результат показывает предупреждение о том, что пилот выбирает класс даже при низкой оценке. [Обучение](docs/dataset-plan.md#28-повторное-обучение-для-пяти-и-семи-видов-проблем) · [Сравнение окон](docs/dataset-plan.md#29-сравнение-способов-анализа-длительной-записи).

```powershell
python -m ml.export_audio_model ml/data/fault_expansion_v1/six_class
python -m ml.prepare_android_parity ml/data/rashmi_raw ml/data/fault_expansion_v1/six_class_prepared ml/data/fault_expansion_v1/six_class/model.pt ml/data/window_comparison_v1/android_parity --from-prepared --three-window
.\gradlew.bat '-Pandroid.overridePathCheck=true' '-PacousticModelDir=ml/data/fault_expansion_v1/six_class/android' '-PacousticParityDir=ml/data/window_comparison_v1/android_parity' :app:assembleDebug :app:assembleDebugAndroidTest
```

Первые две команды нужны при подготовке локальных артефактов. Для экспорта используйте те же библиотеки Python, что для `2.0-experimental`.

## Границы MVP

Не входят сервер, авторизация, облачное хранение, синхронизация, OBD-II, управление электронными системами автомобиля, диагностика всех неисправностей, автоматическое обновление модели и сложное администрирование. Основной сценарий записи — контролируемое получение сигналов на неподвижном автомобиле.

## Согласованность

Поведение определяет `requirements.md`; компоненты — `architecture.md`; форматы — `data-contracts.md`; ML-процесс — `dataset-plan.md`; порядок работ — `roadmap.md`. При конфликте Devin не выбирает трактовку молча: фиксирует конфликт, предлагает исправление и запрашивает подтверждение, если затрагиваются архитектура, контракты или объём MVP.

Статусы: `не начато`, `в разработке`, `заблокировано`, `реализовано`, `проверено`. Создание кода означает `реализовано`, но не `проверено`. Не указывайте неподтверждённые метрики, неисправности, совместимость или результаты тестов.
