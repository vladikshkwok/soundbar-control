# soundbar-control

Управление саундбаром **Samsung HW-Q600F** по Bluetooth Classic (SPP) — без пульта.

Основа репозитория — **Android-приложение** (`android/`): нативное Java-приложение через RFCOMM SPP, без Gradle. **Windows CLI** (`soundbar.py`) — вторичный клиент для быстрых команд с ПК: Python + pyserial через виртуальный COM-порт SPP-службы (фолбэк — AF_BTH-сокет).

[English] · **Русский**

## Что работает по SPP напрямую

| Настройка | Команда | Примечания |
|---|---|---|
| Режим звука | EE 04 | Standard, Surround Sound, Game Pro, Adaptive Sound, DTS Virtual:X |
| Уровень сабвуфера | EE 05 | −12 и −6…+6; сырое значение = уровень + 12 |
| 7-полосный EQ | EE 06 | −6…+6 на полосу, запечковано полу-байтами (nibble = уровень + 6) |
| DRC | EE 0x13 | 0 — выкл, 1 — вкл; саундбар отвечает эхом кадра |

Всё остальное — громкость, тон (ВЧ/НЧ), уровни каналов, тумблеры (Voice/Night/Grouping/Private Rear/Virtual), SYNC — на HW-Q600F **только с пульта**: SPP-команды для них нет. Кадр состояния громкости EE 02 при этом остаётся константой `6E 07 03 00 00`. Android-приложение закрывает тон/каналы/тумблеры звуковыми профилями, эмулирующими нажатия кнопок пульта.

Общая громкость управляется устройством: ползунком громкости Windows (AVRCP absolute volume) в CLI и системной громкостью в приложении.

## Android-приложение

Основной клиент — всё из списка ниже работает на саундбаре по SPP, плюс эмуляция кнопок пульта для настроек только с пульта.

- Само находит саундбар по имени и подключается (имя содержит "soundbar" / "q-series" / "q600" — MAC при перепаривании меняется, имя нет).
- Нижняя навигация: **Главная** (режим звука, сабвуфер, DRC, профили звука), **Эквалайзер** (7 полос, пресеты Ровный/Диалоги/Кино/Музыка, сброс), **Журнал** (лог кадров, скан EE-команд, сброс DRC).
- Звуковые профили (Кино / Игры / Музыка / Ночной) применяют режим + уровни каналов/тона + сабвуфер + тумблеры одним нажатием через эмуляцию кнопок пульта.
- Все SPP-кадры логируются в `/sdcard/Android/data/com.vladikshkwok.soundbarcontrol/files/spp.log` с таймстемпами.

Сборка (нужны JDK 17+ и Android SDK с build-tools 36 и platform android-35; Gradle не требуется):

```powershell
powershell -ExecutionPolicy Bypass -File android\build-apk.ps1
adb install -r android\soundbar-control.apk
```

Результат — `android/soundbar-control.apk`, подписан стабильным debug-ключом `android/debug.keystore` (в git не попадает), minSdk 23 / target 35.

## Windows CLI

Требования: Windows с Bluetooth Classic, Python 3 и pyserial.

```sh
pip install -r requirements.txt
python soundbar.py <адрес> <команда>
```

`<адрес>` — Bluetooth-адрес саундбара в формате `XX:XX:XX:XX:XX:XX` (например `4A:D1:A5:10:52:68`). Саундбар должен быть в режиме Bluetooth (или включён по питанию в режим ожидания), иначе SPP-служба неактивна.

| Команда | Назначение |
|---|---|
| `read` | Текущее состояние (режим, сабвуфер, эквалайзер) |
| `modes` | Список доступных режимов звука |
| `mode <название>` | Установить режим |
| `woofer-range` | Список доступных уровней сабвуфера |
| `woofer <значение>` | Установить уровень сабвуфера |
| `eq <l0> <l1> <l2> <l3> <l4> <l5> <l6>` | Установить 7 полос EQ (−6…+6): 150 Гц, 300 Гц, 600 Гц, 1,2 кГц, 2,5 кГц, 5 кГц, 10 кГц |
| `drc <0\|1>` | DRC: 0 — выкл, 1 — вкл |

Примеры:

```sh
python soundbar.py 4A:D1:A5:10:52:68 mode "Game Pro"
python soundbar.py 4A:D1:A5:10:52:68 woofer -3
python soundbar.py 4A:D1:A5:10:52:68 eq 0 0 0 0 0 0 0
python soundbar.py 4A:D1:A5:10:52:68 drc 1
```

## Протокол (кратко)

- Кадр: `FF <маркер ED|EE> <длина> <команда> <полезная нагрузка>`; размер кадра = длина + (4 если EE, иначе 3).
- Идентификация: `ff ed 02 ee 00` → модель `HW-Q600F`.
- Состояние: запрос `ff ee 05 01 00 00 00 00 00`; ответ содержит кадры команд 2 (статус), 4 (режим), 5 (сабвуфер), 6 (EQ), 0x13 (DRC), 0x14 и 0x15 (маркер конца).
- Эмуляция пульта: F3-кадры (страницы 0x34 CH LEVEL / 0x35 TONE / 0x36 SYNC / 0x37 сабвуфер / 0x3c EQ, значение вверх/вниз 0x1b/0x1c, следующая/предыдущая полоса 0x0c/0x42, подтверждение 0x40) и F5-кадры (пункты меню, например 0x19 — меню настроек).
- В Windows COM-порт SPP ищется по hwid службы BTHENUM (перевёрнутый MAC + `1101`); после переподключений может меняться.
- Протокол раскодирован из прошивки (`research/samsung-hw-q600f` в родительском воркспейсе) и подтверждён живьём по SPP.

## Тесты

```sh
python -m unittest test_soundbar
```

Юнит-тесты не требуют Bluetooth. Аппаратный дымовой тест (саундбар включён, режим BT):

```sh
python soundbar.py 4A:D1:A5:10:52:68 read
```

### Если после пачки тестовых команд пропал голос или центр

Пачка быстрых SPP-команд может оставить DSP саундбара в переходном состоянии, невидимом в настройках: уровни каналов на 0, режим Standard — но обработка центрального канала заглушена, и до сабвуфера добивает только низ голоса. Смена режима или уровней не помогает; помогает полный сброс — зажать **+** и **−** на саундбаре.

## Сообщество и связанные проекты

- [ha_samsung_soundbar_local](https://github.com/V4n1X/ha_samsung_soundbar_local) — интеграция Home Assistant с локальным управлением Wi-Fi-саундбаров Samsung: HTTP/XML API на порту 56001, сабвуфер −12…+6, 7-полосные пресеты EQ, режим звука. Та же предметная область, но другой транспорт (LAN вместо SPP); у HW-Q600F нет Wi-Fi, поэтому только SPP.
- Reddit r/Soundbars: [впечатления владельцев](https://www.reddit.com/r/Soundbars/comments/1oczmxc/anyone_own_the_samsung_q600f_need_your_thoughts/), [лучшие настройки](https://www.reddit.com/r/Soundbars/comments/1y17il7/best_settings_for_samsung_q600f/), [советы по настройке](https://www.reddit.com/r/Soundbars/comments/1y9njw0/samsung_q600f_settings/).
- [AVForums](https://www.avforums.com/threads/checking-currently-installed-firmware-on-samsung-soundbar.2307575) — треды по саундбарам Samsung (прошивка, настройки).
- [DNS-shop.ru](https://www.dns-shop.ru/product/opinion/8e1fddbb37afd582/saundbar-samsung-hw-q600f-cernyj) — отзывы покупателей на русском.