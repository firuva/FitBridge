# Протокол Galaxy Fit 3 / Galaxy Fit 3 protocol

[Русский](#русский) | [English](#english)

Всё ниже установлено на реальных часах SM-R390, прошивка `R390XXU0AZA3`, телефон SM-J260F (Android 8.1).

---

## Русский

### 1. Транспорт BLE

- GATT-сервис: `00001a1a-0000-1000-8000-00805f9b34fb`
- Характеристика notify: `797ae4e9-2e58-4fe8-b48d-b5c79599fb9b`
- Характеристика write: `63e30bad-4206-4596-839f-e47cbf7a4b5d`
- CCCD: `00002902-…`, записать `01 00` (enable notification).
- ATT MTU: запрашиваем 517, минимум 108 (иначе handshake-кадр 105 байт не пройдёт).

### 2. Handshake (capability exchange)

Часы первыми шлют «сырой» кадр из 105 байт прямо в notify-характеристику:

- byte0 = 104 (длина), byte1 = `0x14` (capability request);
- байты 0x2c-0x2d (BE) - transport MTU (у нас 500);
- далее описание пира: версия протокола, ПО, product/manufacturer/friendly name.

Ответ: тот же кадр, byte1 меняем на `0x15`. После этого канал SAP считается готовым.

### 3. Кадрирование SAP

```
prefix(len: 2 байта BE; при MTU >= 256 ещё CRC16 BE от длины)
body
CRC16(body) BE
```

`body`:

- одиночное сообщение: `flags, seq, svc, svc, payload`, где flags = 0, seq = 0x40;
- фрагменты: `flags, seq, payload`, где биты 1..2 flags = kind (0 single, 1 first, 2 continue, 3 last).

CRC-16/ARC: полином 0xA001 (реверс 0x8005), init 0.

### 4. SAMessageData

Байт заголовка = `format << 7 | type << 6 | id`.

- `format` = 1: variable, после заголовка идёт байт count, затем пары id + значение.
- `format` = 0: fixed, без count, пары id + значение до конца.
- Размер значения зависит от типа параметра: byte = 1, short = 2 LE, int = 4 LE, long = 8 LE, string = длина (1 байт) + UTF-8.

### 5. Сервисы

| id | Сервис |
|---|---|
| 1 | OOBE |
| 4 | Location |
| 5 | Weather |
| 6 | WatchFace |
| 7 | Notifications |
| 8 | Calendar |
| 9 | Media |
| 10 | Health |
| 11 | Settings |
| 15 | Widgets |
| 18 | QuickMessages |
| 19 | QuickPanel |
| 24 | Apps |
| 30 | OTA / FileTransfer |

### 6. OOBE (сервис 1)

1. WatchInfo: `01 04 02 00 00 00 05 00 0e` → ответ `0x41` (содержит версию прошивки).
2. DeviceStatus: `02 01 00` → ответ `0x42`.
3. InitSettings: `83 01 <locale LE16> 02 00 03 <len> <epoch ASCII> 04 <знак> <смещение сек LE16> 05 <24h>` → `0x43`.
4. UserAgreement: `84 01 01` → `0x44`.

### 7. Батарея (сервис 11)

Запрос - сообщение id 2. Ответ `0x42`: параметр 5 = уровень %, параметр 6 = зарядка.

### 8. Здоровье (сервис 10)

- Проба хоста: одиночный байт `0x34` (fixed id 52).
- GM capability (id 34) → ответ `E2 06 D0 02 D1 00 D2 <7006011 LE> D3 <6040000 LE> E0 <seq> E1 <proto>`.
- Wearable capability (id 32) → ответ `E0` с `A1=04 51`.
- SYNC_DATA ack: `42 02 E0 <seq LE16> 04 02 01 01`.
- REQUEST_DATA ответ: `43 E0 <seq LE16> 04 02 01 01`.
- Большие данные чанками: `3F <08|flag> <номер LE32> <данные>`; ack `3E <09|08> <кол-во LE32>`.
- Записи шагомера (тип 7): 58 байт, байт 0 - continuation, шаги в байтах 22-25 (поле 0x10), время в байтах 2-5; эпоха 1990-01-01 = +631152000 сек.
- Пульс (тип 10) поле 32, стресс (19) поле 96, SpO2 (112) поле 169; запись = cont, длина LE32, TLV; таймстемп-поля 1, 2, 3, 5, 151, 153 по 4 байта.

### 9. Уведомления (сервис 7)

Новое уведомление:

```
80 <count> 00 01 01 <seq LE32> 06 <len> <appId> 02 <millis LE64>
03 <title> 04 <len16> <body> 0e <appName> 0f 01 10 00
[0c <category>] [0d 01] [09 <len> APP_ICON_<appId>] [13 01] 12 <package>
```

- Параметр 1 - sequence уведомления, appId - строка в параметре 6.
- Иконки: capability-запрос `0D` (один байт) → ответ id 13: параметр 5 = формат (1 = mono 1bpp, 2 = RGB565, 3 = RGBA8888, 5 = RGB565 + маска), параметр 6 = количество размеров + размеры (у Fit3 формат 3, 52 и 112 px).
- Запрос иконки от часов: `03 09 <len> APP_ICON_<appId> 23 <size>`.
- Ответ: `43 09 <url> 07 <len32> <raw> 23 <size LE32>`.
- Большие иконки (> 980 байт) - чанками: `3F <(version<<3)|flag> <chunkNumber LE32> <до 974 байт>`, flag 0/1/2 = first/middle/last; ack часов `3E <(version<<3)|result>`, result != 0 - успех.
- Подтверждение уведомления: `40 01 <seq LE32> 0B <result>` (1 = принято).

### 10. Порядок меню (сервисы 15/19/24) и быстрые ответы (18)

- Чтение: фиксированный запрос id 0 (один байт `00`).
- Запись: `01 <count> (03 <id> 02 <order>)…` для карточек и панели.
- Приложения: `01 02 01 03 <count> (00 <id> 01 <order>)…`, order с единицы.
- Быстрые ответы: `00 00 <count> (01 <len> <text>)…`, до 20 текстов; включение: `02 03 <0|1>`.

---

## English

### 1. BLE transport

- GATT service: `00001a1a-0000-1000-8000-00805f9b34fb`
- Notify characteristic: `797ae4e9-2e58-4fe8-b48d-b5c79599fb9b`
- Write characteristic: `63e30bad-4206-4596-839f-e47cbf7a4b5d`
- CCCD: `00002902-…`, write `01 00` to enable notifications.
- ATT MTU: request 517, minimum 108 (the 105-byte handshake frame needs it).

### 2. Handshake (capability exchange)

The band sends a raw 105-byte frame on the notify characteristic:

- byte0 = 104 (length), byte1 = `0x14` (capability request);
- bytes 0x2c-0x2d (BE) = transport MTU (500 on our unit);
- then the peer description: protocol version, software version, product/manufacturer/friendly name.

Reply with the same frame and byte1 changed to `0x15`. The SAP channel is then ready.

### 3. SAP framing

```
prefix(len: 2 bytes BE; with MTU >= 256 also CRC16 BE of the length)
body
CRC16(body) BE
```

`body`:

- single message: `flags, seq, svc, svc, payload` with flags = 0, seq = 0x40;
- fragments: `flags, seq, payload` with flags bits 1..2 = kind (0 single, 1 first, 2 continue, 3 last).

CRC-16/ARC: polynomial 0xA001 (reflected 0x8005), init 0.

### 4. SAMessageData

Header byte = `format << 7 | type << 6 | id`.

- `format` = 1: variable, a count byte follows, then id + value pairs.
- `format` = 0: fixed, no count, id + value pairs until the end.
- Value size by parameter type: byte = 1, short = 2 LE, int = 4 LE, long = 8 LE, string = length byte + UTF-8.

### 5. Services

1 OOBE, 4 Location, 5 Weather, 6 WatchFace, 7 Notifications, 8 Calendar, 9 Media,
10 Health, 11 Settings, 15 Widgets, 18 QuickMessages, 19 QuickPanel, 24 Apps, 30 OTA/FileTransfer.

### 6. OOBE (service 1)

1. WatchInfo: `01 04 02 00 00 00 05 00 0e` → reply `0x41` (carries the firmware version).
2. DeviceStatus: `02 01 00` → `0x42`.
3. InitSettings: `83 01 <locale LE16> 02 00 03 <len> <epoch ASCII> 04 <sign> <offset sec LE16> 05 <24h>` → `0x43`.
4. UserAgreement: `84 01 01` → `0x44`.

### 7. Battery (service 11)

Request: message id 2. Reply `0x42`: param 5 = level %, param 6 = charging.

### 8. Health (service 10)

- Host probe: single byte `0x34` (fixed id 52).
- GM capability (id 34) → reply `E2 06 D0 02 D1 00 D2 <7006011 LE> D3 <6040000 LE> E0 <seq> E1 <proto>`.
- Wearable capability (id 32) → reply `E0` with `A1=04 51`.
- SYNC_DATA ack: `42 02 E0 <seq LE16> 04 02 01 01`.
- REQUEST_DATA reply: `43 E0 <seq LE16> 04 02 01 01`.
- Large data in chunks: `3F <08|flag> <number LE32> <data>`; ack `3E <09|08> <count LE32>`.
- Pedometer records (type 7): 58 bytes, byte 0 = continuation, steps in bytes 22-25 (field 0x10), time in bytes 2-5; epoch 1990-01-01 = +631152000 sec.
- Heart rate (type 10) field 32, stress (19) field 96, SpO2 (112) field 169; record = cont, length LE32, TLV; timestamp fields 1, 2, 3, 5, 151, 153 are 4 bytes.

### 9. Notifications (service 7)

New notification:

```
80 <count> 00 01 01 <seq LE32> 06 <len> <appId> 02 <millis LE64>
03 <title> 04 <len16> <body> 0e <appName> 0f 01 10 00
[0c <category>] [0d 01] [09 <len> APP_ICON_<appId>] [13 01] 12 <package>
```

- Param 1 is the notification sequence; the app id travels as a string in param 6.
- Icons: capability request `0D` (single byte) → reply id 13: param 5 = format (1 = 1bpp mono, 2 = RGB565, 3 = RGBA8888, 5 = RGB565 + alpha mask), param 6 = size count + sizes (Fit3: format 3, 52 and 112 px).
- Band icon request: `03 09 <len> APP_ICON_<appId> 23 <size>`.
- Reply: `43 09 <url> 07 <len32> <raw> 23 <size LE32>`.
- Large icons (> 980 bytes) are chunked: `3F <(version<<3)|flag> <chunkNumber LE32> <up to 974 bytes>`, flag 0/1/2 = first/middle/last; band ack `3E <(version<<3)|result>`, result != 0 means success.
- Notification ack: `40 01 <seq LE32> 0B <result>` (1 = accepted).

### 10. Menu order (services 15/19/24) and quick replies (18)

- Read: fixed request id 0 (single byte `00`).
- Write: `01 <count> (03 <id> 02 <order>)…` for widgets and the quick panel.
- Apps: `01 02 01 03 <count> (00 <id> 01 <order>)…`, one-based order.
- Quick replies: `00 00 <count> (01 <len> <text>)…`, up to 20 texts; enable: `02 03 <0|1>`.
