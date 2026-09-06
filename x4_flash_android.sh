#!/usr/bin/env bash
# =============================================================================
# Xteink X4 Flasher for Android 16 + Termux + root
# =============================================================================
# Прошивка .bin и переключение OTA-слотов Xteink X4 (ESP32-C3)
# через USB-C OTG с Android-телефона.
#
# Требования:
#   - Android с root-доступом
#   - Termux с установленными: python, python-pip, pyserial, esptool==4.8.1
#   - Патч pyserial для Android (см. setup)
#   - USB-C OTG кабель + Xteink X4
#
# Использование:
#   chmod +x x4_flash_android.sh
#   ./x4_flash_android.sh
# =============================================================================

set -uo pipefail

# ---------------------------------------------------------------------------
# Константы
# ---------------------------------------------------------------------------
TERMUX_PREFIX="/data/data/com.termux/files/usr"
TERMUX_HOME="/data/data/com.termux/files/home"
PYTHON="${TERMUX_PREFIX}/bin/python"

CHIP="esp32c3"
DEFAULT_PORT="/dev/ttyACM0"
DEFAULT_BAUD="115200"

# Адреса разделов Xteink X4 (flash 16 MiB)
OTADATA_ADDR=0x0E000
OTADATA_SIZE=0x2000
APP0_ADDR=0x10000
APP1_ADDR=0x650000
APP_SLOT_SIZE=0x640000     # 6400 KiB = 6553600 bytes
BOOTLOADER_ADDR=0x000000
PARTITIONS_ADDR=0x008000

# Каталог скрипта
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# ---------------------------------------------------------------------------
# Цвета
# ---------------------------------------------------------------------------
CYAN='\033[96m'
GREEN='\033[92m'
YELLOW='\033[93m'
RED='\033[91m'
BOLD='\033[1m'
RESET='\033[0m'

banner() {
    echo ""
    echo -e "${BOLD}${CYAN}------------------------------------------------------------${RESET}"
    echo -e "${BOLD}${CYAN}  $1${RESET}"
    echo -e "${BOLD}${CYAN}------------------------------------------------------------${RESET}"
    echo ""
}

ok()   { echo -e "${GREEN}[OK]${RESET} $1"; }
warn() { echo -e "${YELLOW}[!!]${RESET} $1"; }
err()  { echo -e "${RED}[XX]${RESET} $1"; }
info() { echo -e "     $1"; }

# ---------------------------------------------------------------------------
# Запуск команд через root (su -c)
# ---------------------------------------------------------------------------
# На Android обычные процессы не имеют доступа к /dev/ttyACM0.
# Все команды esptool выполняются через su -c с передачей Termux-окружения.
# ---------------------------------------------------------------------------
run_root() {
    local cmd_str
    cmd_str="$(printf '%q ' "$@")"
    su -c "export PATH=${TERMUX_PREFIX}/bin:\$PATH; export LD_LIBRARY_PATH=${TERMUX_PREFIX}/lib; ${cmd_str}"
}

# ---------------------------------------------------------------------------
# Обёртка esptool
# ---------------------------------------------------------------------------
run_esptool() {
    run_root "${PYTHON}" -m esptool \
        --chip "${CHIP}" \
        --port "${PORT}" \
        --baud "${BAUD}" \
        "$@"
}

# ---------------------------------------------------------------------------
# Ввод пользователя
# ---------------------------------------------------------------------------
ask_port() {
    local ans
    echo -en "${YELLOW}USB-порт [${DEFAULT_PORT}]: ${RESET}"
    read -r ans
    PORT="${ans:-$DEFAULT_PORT}"
}

ask_baud() {
    local ans
    echo -en "${YELLOW}Baud rate [${DEFAULT_BAUD}]: ${RESET}"
    read -r ans
    BAUD="${ans:-$DEFAULT_BAUD}"
}

ask_slot() {
    local prompt="$1"
    local ans
    while true; do
        echo -en "${YELLOW}${prompt} [0/1]: ${RESET}"
        read -r ans
        case "$ans" in
            0|1) REPLY="$ans"; return ;;
            *)   warn "Введите 0 (app0/ota_0) или 1 (app1/ota_1)." ;;
        esac
    done
}

ask_yn() {
    local prompt="$1"
    local default="${2:-n}"
    local ans
    while true; do
        if [[ "$default" == "y" ]]; then
            echo -en "${YELLOW}${prompt} [Y/n]: ${RESET}"
        else
            echo -en "${YELLOW}${prompt} [y/N]: ${RESET}"
        fi
        read -r ans
        ans="${ans:-$default}"
        case "$ans" in
            [yY]|[yY][eE][sS]) return 0 ;;
            [nN]|[nN][oO])     return 1 ;;
            *)                 warn "Введите y или n." ;;
        esac
    done
}

# ---------------------------------------------------------------------------
# Генерация otadata
# ---------------------------------------------------------------------------
# Формат otadata (8 KiB = 2 сектора по 4 KiB):
#   Сектор 0: [ota_seq:4 LE] [padding:28 bytes 0xFF] [crc32:4 LE] [padding:4064 bytes 0xFF]
#   Сектор 1: все 0xFF (стёртый)
#
# Загрузчик выбирает слот: (ota_seq - 1) % num_ota_slots
#   slot 0 -> ota_seq=1 (или 3, 5, ...)
#   slot 1 -> ota_seq=2 (или 4, 6, ...)
# ---------------------------------------------------------------------------
build_otadata() {
    local slot="$1"
    local output_path="$2"
    "${PYTHON}" - "$slot" "$output_path" <<'PYEOF'
import sys, struct, binascii

slot = int(sys.argv[1])
output = sys.argv[2]

ota_seq = slot + 1
seq_bytes = struct.pack("<I", ota_seq)
crc = binascii.crc32(seq_bytes, 0xFFFFFFFF) & 0xFFFFFFFF

sector0 = seq_bytes + b"\xff" * 24 + struct.pack("<I", crc)
sector0 = sector0.ljust(0x1000, b"\xff")
sector1 = b"\xff" * 0x1000

with open(output, "wb") as f:
    f.write(sector0 + sector1)

print(f"otadata: slot={slot} ota_seq={ota_seq} crc=0x{crc:08X}", file=sys.stderr)
PYEOF
}

# ---------------------------------------------------------------------------
# Проверка окружения
# ---------------------------------------------------------------------------
check_environment() {
    banner "Проверка окружения"

    # Termux Python
    if [[ ! -x "$PYTHON" ]]; then
        err "Python не найден: $PYTHON"
        info "Установите: pkg install python"
        return 1
    fi
    ok "Python: $PYTHON"

    # esptool
    local ver
    ver="$(run_root "${PYTHON}" -m esptool version 2>&1 | head -1)" || true
    if [[ -n "$ver" ]]; then
        ok "esptool: $ver"
    else
        err "esptool не установлен или не запускается."
        info "Установка:"
        info "  python -m pip install --no-cache-dir pyserial reedsolo bitstring ecdsa pyyaml intelhex rich-click click"
        info "  python -m pip install --no-cache-dir esptool==4.8.1"
        return 1
    fi

    # pyserial patch
    local patch_check
    patch_check="$("${PYTHON}" - <<'PY'
from pathlib import Path
import serial
p = Path(serial.__file__).parent / "tools" / "list_ports_posix.py"
s = p.read_text()
print("patched" if "plat == 'android'" in s else "not_patched")
PY
)" 2>/dev/null || patch_check="error"

    if [[ "$patch_check" == *"patched"* ]]; then
        ok "pyserial: пропатчен для Android"
    else
        warn "pyserial не пропатчен для Android."
        info "Применить патч? (рекомендуется)"
        if ask_yn "Пропатчить pyserial сейчас?" "y"; then
            apply_pyserial_patch
        fi
    fi

    return 0
}

# ---------------------------------------------------------------------------
# Патч pyserial для Android
# ---------------------------------------------------------------------------
apply_pyserial_patch() {
    info "Применяю патч pyserial для Android..."
    "${PYTHON}" - <<'PY'
from pathlib import Path
import serial

p = Path(serial.__file__).parent / "tools" / "list_ports_posix.py"
s = p.read_text()

backup = p.with_suffix(".py.bak")
if not backup.exists():
    backup.write_text(s)

old = "if plat[:5] == 'linux':"
new = "if plat[:5] == 'linux' or plat == 'android':"

if new in s:
    print("already patched:", p)
elif old in s:
    s = s.replace(old, new, 1)
    p.write_text(s)
    print("patched:", p)
else:
    print("ERROR: expected string not found in", p)
    raise SystemExit(1)
PY
    if [[ $? -eq 0 ]]; then
        ok "pyserial пропатчен."
    else
        err "Ошибка патча pyserial."
    fi
}

# ---------------------------------------------------------------------------
# Проверка подключения устройства
# ---------------------------------------------------------------------------
check_device() {
    banner "Проверка устройства"

    info "Проверяю порт ${PORT}..."
    local dev_info
    dev_info="$(run_root ls -l "${PORT}" 2>&1)" || true

    if [[ "$dev_info" == *"No such file"* ]] || [[ "$dev_info" == *"cannot access"* ]]; then
        err "Устройство не найдено на порту ${PORT}"
        info "Подключите Xteink X4 через USB-C OTG."
        info "Проверьте: su -c 'ls -l /dev/ttyACM* /dev/ttyUSB* 2>/dev/null'"
        return 1
    fi
    ok "Порт: $dev_info"

    info "Читаю chip ID..."
    if run_esptool chip_id 2>&1; then
        ok "ESP32-C3 обнаружен."
    else
        err "Не удалось подключиться к чипу."
        info "Попробуйте переподключить USB или уменьшить baud rate."
        return 1
    fi
}

# ---------------------------------------------------------------------------
# Чтение текущего OTA-состояния
# ---------------------------------------------------------------------------
read_ota_status() {
    banner "Текущее OTA-состояние"

    local tmp_otadata="${SCRIPT_DIR}/.x4_otadata_read.bin"

    info "Читаю otadata с 0x$(printf '%X' "$OTADATA_ADDR")..."
    if ! run_esptool read_flash \
        "0x$(printf '%X' "$OTADATA_ADDR")" "0x$(printf '%X' "$OTADATA_SIZE")" \
        "$tmp_otadata" 2>&1; then
        err "Ошибка чтения otadata."
        rm -f "$tmp_otadata"
        return 1
    fi

    # Парсинг otadata
    "${PYTHON}" - "$tmp_otadata" <<'PYEOF'
import sys, struct

path = sys.argv[1]
with open(path, "rb") as f:
    data = f.read()

# Сектор 0: первые 4096 байт
sector0 = data[:0x1000]
ota_seq = struct.unpack_from("<I", sector0, 0)[0]
stored_crc = struct.unpack_from("<I", sector0, 28)[0]

if ota_seq == 0xFFFFFFFF:
    print("  OTA-состояние: не задано (otadata стёрта)")
    sys.exit(0)

import binascii
seq_bytes = struct.pack("<I", ota_seq)
expected_crc = binascii.crc32(seq_bytes, 0xFFFFFFFF) & 0xFFFFFFFF

crc_ok = "OK" if stored_crc == expected_crc else "MISMATCH"
slot = (ota_seq - 1) % 2

print(f"  ota_seq:     0x{ota_seq:08X} ({ota_seq})")
print(f"  CRC:         0x{stored_crc:08X} (expected 0x{expected_crc:08X}) [{crc_ok}]")
print(f"  Активный слот: {slot} (app{slot} / ota_{slot})")
print(f"  Адрес:       0x{0x10000 if slot == 0 else 0x650000:06X}")
PYEOF

    rm -f "$tmp_otadata"
}

# ---------------------------------------------------------------------------
# Прошивка app-only (один .bin в один слот + переключение)
# ---------------------------------------------------------------------------
flash_app_only() {
    local bin_file="$1"
    local bin_path="${SCRIPT_DIR}/${bin_file}"
    local bin_size

    bin_size="$(stat -c %s "$bin_path" 2>/dev/null || stat -f %z "$bin_path" 2>/dev/null)"

    if (( bin_size > APP_SLOT_SIZE )); then
        err "Файл слишком большой: ${bin_size} bytes (лимит: ${APP_SLOT_SIZE})"
        return 1
    fi

    info "Файл: ${bin_file} (${bin_size} bytes)"

    ask_slot "В какой слот прошить?"
    local slot="$REPLY"
    local addr
    if [[ "$slot" == "0" ]]; then
        addr=$APP0_ADDR
    else
        addr=$APP1_ADDR
    fi

    echo ""
    info "Запись ${bin_file} в слот ${slot} (0x$(printf '%X' "$addr"))..."
    info "Используется --no-stub для надёжности через USB CDC ACM."
    echo ""

    if ! run_esptool --no-stub write_flash \
        "0x$(printf '%X' "$addr")" "$bin_path" 2>&1; then
        err "Ошибка записи прошивки."
        return 1
    fi

    ok "Прошивка записана в слот ${slot}."

    echo ""
    if ask_yn "Сделать слот ${slot} активным?" "y"; then
        set_active_slot "$slot"
    fi
}

# ---------------------------------------------------------------------------
# Прошивка двух .bin файлов в разные слоты
# ---------------------------------------------------------------------------
flash_two_bins() {
    local bin1="$1"
    local bin2="$2"
    local path1="${SCRIPT_DIR}/${bin1}"
    local path2="${SCRIPT_DIR}/${bin2}"

    for p in "$path1" "$path2"; do
        local sz
        sz="$(stat -c %s "$p" 2>/dev/null || stat -f %z "$p" 2>/dev/null)"
        if (( sz > APP_SLOT_SIZE )); then
            err "$(basename "$p") слишком большой: ${sz} bytes (лимит: ${APP_SLOT_SIZE})"
            return 1
        fi
    done

    echo ""
    info "Первый файл: ${bin1}"
    ask_slot "В какой слот прошить первый файл?"
    local slot1="$REPLY"
    local addr1
    if [[ "$slot1" == "0" ]]; then addr1=$APP0_ADDR; else addr1=$APP1_ADDR; fi

    echo ""
    info "Запись ${bin1} в слот ${slot1}..."
    if ! run_esptool --no-stub write_flash \
        "0x$(printf '%X' "$addr1")" "$path1" 2>&1; then
        err "Ошибка записи первого файла."
        return 1
    fi
    ok "${bin1} -> слот ${slot1}"

    echo ""
    info "Второй файл: ${bin2}"
    ask_slot "В какой слот прошить второй файл?"
    local slot2="$REPLY"
    local addr2
    if [[ "$slot2" == "0" ]]; then addr2=$APP0_ADDR; else addr2=$APP1_ADDR; fi

    echo ""
    info "Запись ${bin2} в слот ${slot2}..."
    if ! run_esptool --no-stub write_flash \
        "0x$(printf '%X' "$addr2")" "$path2" 2>&1; then
        err "Ошибка записи второго файла."
        return 1
    fi
    ok "${bin2} -> слот ${slot2}"

    echo ""
    ask_slot "Какой слот сделать активным?"
    set_active_slot "$REPLY"
}

# ---------------------------------------------------------------------------
# Полная прошивка (bootloader + partitions + otadata + app0 + app1)
# ---------------------------------------------------------------------------
full_flash() {
    local app_bin="$1"
    local app_path="${SCRIPT_DIR}/${app_bin}"
    local bootloader_path="${SCRIPT_DIR}/bootloader.bin"
    local partitions_path="${SCRIPT_DIR}/partitions.bin"

    local app_size
    app_size="$(stat -c %s "$app_path" 2>/dev/null || stat -f %z "$app_path" 2>/dev/null)"
    if (( app_size > APP_SLOT_SIZE )); then
        err "App .bin слишком большой: ${app_size} bytes (лимит: ${APP_SLOT_SIZE})"
        return 1
    fi

    for f in "$bootloader_path" "$partitions_path"; do
        if [[ ! -f "$f" ]]; then
            err "Не найден: $(basename "$f")"
            return 1
        fi
    done

    ask_slot "Какой слот сделать активным после полной прошивки?"
    local active="$REPLY"

    info "Генерирую otadata для слота ${active}..."
    local tmp_otadata="${SCRIPT_DIR}/.x4_otadata_tmp.bin"
    build_otadata "$active" "$tmp_otadata"

    info "Полная прошивка: bootloader + partitions + otadata + app0 + app1"
    info "Оба OTA-слота получат одну прошивку, чтобы не загрузился старый."
    echo ""

    # write_flash с несколькими адресами — одна команда для атомарности
    if ! run_esptool --no-stub write_flash \
        "0x$(printf '%X' "$BOOTLOADER_ADDR")" "$bootloader_path" \
        "0x$(printf '%X' "$PARTITIONS_ADDR")" "$partitions_path" \
        "0x$(printf '%X' "$OTADATA_ADDR")" "$tmp_otadata" \
        "0x$(printf '%X' "$APP0_ADDR")" "$app_path" \
        "0x$(printf '%X' "$APP1_ADDR")" "$app_path" 2>&1; then
        err "Полная прошивка завершилась с ошибкой."
        rm -f "$tmp_otadata"
        return 1
    fi

    rm -f "$tmp_otadata"
    ok "Полная прошивка завершена. Активный слот: ${active}."
}

# ---------------------------------------------------------------------------
# Установка активного слота (запись otadata)
# ---------------------------------------------------------------------------
set_active_slot() {
    local slot="$1"
    local ota_seq=$(( slot + 1 ))

    info "Подготовка otadata: slot=${slot}, ota_seq=${ota_seq}..."

    local tmp_otadata="${SCRIPT_DIR}/.x4_otadata_tmp.bin"
    build_otadata "$slot" "$tmp_otadata"

    info "Стираю otadata..."
    if ! run_esptool erase_region \
        "0x$(printf '%X' "$OTADATA_ADDR")" \
        "0x$(printf '%X' "$OTADATA_SIZE")" 2>&1; then
        warn "erase_region не поддерживается, пробую erase_flash с адресом..."
    fi

    info "Записываю otadata..."
    if ! run_esptool write_flash \
        "0x$(printf '%X' "$OTADATA_ADDR")" "$tmp_otadata" 2>&1; then
        err "Не удалось записать otadata."
        rm -f "$tmp_otadata"
        return 1
    fi

    rm -f "$tmp_otadata"
    ok "Активный слот: ${slot} (app${slot} / ota_${slot} / ota_seq=${ota_seq})"
}

# ---------------------------------------------------------------------------
# Бэкап полной flash
# ---------------------------------------------------------------------------
backup_flash() {
    local backup_path="${SCRIPT_DIR}/x4_backup_$(date +%Y%m%d_%H%M%S).bin"

    echo ""
    echo -en "${YELLOW}Путь для бэкапа [${backup_path}]: ${RESET}"
    local ans
    read -r ans
    backup_path="${ans:-$backup_path}"

    info "Читаю всю flash (16 MiB) через --no-stub..."
    info "Это займёт ~30 минут при baud ${BAUD}."
    echo ""

    if ! run_esptool --no-stub read_flash \
        "0x0" "0x1000000" "$backup_path" 2>&1; then
        err "Ошибка чтения flash."
        return 1
    fi

    local fsize
    fsize="$(stat -c %s "$backup_path" 2>/dev/null || stat -f %z "$backup_path" 2>/dev/null)"
    ok "Бэкап сохранён: ${backup_path} (${fsize} bytes)"

    info "SHA-256:"
    run_root sha256sum "$backup_path" 2>/dev/null || \
        "${PYTHON}" -c "
import hashlib, sys
h = hashlib.sha256(open(sys.argv[1],'rb').read()).hexdigest()
print(f'  {h}  {sys.argv[1]}')
" "$backup_path"
}

# ---------------------------------------------------------------------------
# Восстановление из полного бэкапа
# ---------------------------------------------------------------------------
restore_flash() {
    echo ""
    echo -en "${YELLOW}Путь к файлу бэкапа: ${RESET}"
    local backup_path
    read -r backup_path

    if [[ ! -f "$backup_path" ]]; then
        err "Файл не найден: ${backup_path}"
        return 1
    fi

    local fsize
    fsize="$(stat -c %s "$backup_path" 2>/dev/null || stat -f %z "$backup_path" 2>/dev/null)"
    if (( fsize != 16777216 )); then
        warn "Размер бэкапа ${fsize} != 16777216 (16 MiB)."
        if ! ask_yn "Продолжить?" "n"; then
            return 1
        fi
    fi

    info "Восстановление всей flash из: $(basename "$backup_path")"
    info "Используется --no-stub для надёжности."
    echo ""

    if ! run_esptool --no-stub write_flash \
        "0x0" "$backup_path" 2>&1; then
        err "Ошибка восстановления flash."
        return 1
    fi

    ok "Flash восстановлена из бэкапа."
}

# ---------------------------------------------------------------------------
# Меню выбора .bin файла
# ---------------------------------------------------------------------------
select_bin_file() {
    local -a bins=()
    for f in "${SCRIPT_DIR}"/*.bin; do
        [[ -f "$f" ]] || continue
        local name
        name="$(basename "$f")"
        if [[ ! "$name" =~ ^(bootloader\.bin|partitions\.bin|otadata\.bin)$ ]]; then
            bins+=("$name")
        fi
    done

    if [[ ${#bins[@]} -eq 0 ]]; then
        warn "App .bin файлов не найдено в ${SCRIPT_DIR}"
        return 1
    fi

    echo ""
    echo -e "${BOLD}Доступные .bin файлы:${RESET}"
    for i in "${!bins[@]}"; do
        local sz
        sz="$(stat -c %s "${SCRIPT_DIR}/${bins[$i]}" 2>/dev/null || stat -f %z "${SCRIPT_DIR}/${bins[$i]}" 2>/dev/null)"
        printf "  [%d] %-50s %s\n" "$i" "${bins[$i]}" "$(( sz / 1024 ))K"
    done

    echo ""
    local choice
    while true; do
        echo -en "${YELLOW}Выберите номер файла: ${RESET}"
        read -r choice
        if [[ "$choice" =~ ^[0-9]+$ ]] && (( choice >= 0 && choice < ${#bins[@]} )); then
            REPLY="${bins[$choice]}"
            return 0
        fi
        warn "Введите число от 0 до $(( ${#bins[@]} - 1 ))."
    done
}

# ---------------------------------------------------------------------------
# Главное меню
# ---------------------------------------------------------------------------
main_menu() {
    echo ""
    echo -e "${BOLD}Режимы:${RESET}"
    echo "  1 - Прошить .bin в OTA-слот (app-only)"
    echo "  2 - Полная прошивка (bootloader + partitions + app0 + app1)"
    echo "  3 - Переключить активный слот (без прошивки)"
    echo "  4 - Прочитать текущее OTA-состояние"
    echo "  5 - Бэкап всей flash"
    echo "  6 - Восстановление flash из бэкапа"
    echo "  0 - Выход"
    echo ""

    local choice
    echo -en "${YELLOW}Выбор режима [0-6]: ${RESET}"
    read -r choice

    case "$choice" in
        1)
            select_bin_file || return 1
            local bin_file="$REPLY"
            echo ""
            info "Выбран файл: ${bin_file}"
            flash_app_only "$bin_file"
            ;;
        2)
            select_bin_file || return 1
            local bin_file="$REPLY"
            echo ""
            info "Выбран файл: ${bin_file}"
            full_flash "$bin_file"
            ;;
        3)
            ask_slot "Какой слот сделать активным?"
            set_active_slot "$REPLY"
            ;;
        4)
            read_ota_status
            ;;
        5)
            backup_flash
            ;;
        6)
            restore_flash
            ;;
        0)
            info "Выход."
            return 0
            ;;
        *)
            warn "Неизвестный режим."
            return 1
            ;;
    esac
}

# ---------------------------------------------------------------------------
# Установка зависимостей (для первичной настройки)
# ---------------------------------------------------------------------------
setup_deps() {
    banner "Установка зависимостей"

    info "Обновление пакетов Termux..."
    pkg update -y 2>/dev/null || true

    info "Установка базовых пакетов..."
    pkg install -y python python-pip git 2>/dev/null || true

    info "Установка зависимостей esptool..."
    "${PYTHON}" -m pip install --no-cache-dir \
        pyserial reedsolo bitstring ecdsa pyyaml intelhex rich-click click 2>&1

    info "Установка esptool 4.8.1..."
    "${PYTHON}" -m pip install --no-cache-dir esptool==4.8.1 2>&1

    info "Применение патча pyserial..."
    apply_pyserial_patch

    echo ""
    info "Проверка:"
    run_root "${PYTHON}" -m esptool version 2>&1 | head -2

    ok "Установка завершена."
}

# ===========================================================================
# Точка входа
# ===========================================================================
main() {
    banner "Xteink X4 Flasher (Android)"
    info "Среда: Android 16 + Termux + root + USB-C OTG"
    info "Устройство: Xteink X4 на ESP32-C3"

    # Быстрая установка зависимостей
    if [[ "${1:-}" == "--setup" ]]; then
        setup_deps
        return
    fi

    # Порт и baud
    ask_port
    ask_baud

    # Проверка окружения
    if ! check_environment; then
        echo ""
        if ask_yn "Запустить установку зависимостей?" "y"; then
            setup_deps
        else
            err "Окружение не готово. Запустите: $0 --setup"
            exit 1
        fi
    fi

    # Проверка устройства
    if ! check_device; then
        err "Устройство не обнаружено."
        exit 1
    fi

    # Чтение текущего состояния
    read_ota_status

    # Цикл меню
    while true; do
        if main_menu; then
            echo ""
            if ! ask_yn "Выполнить ещё одну операцию?" "y"; then
                break
            fi
        else
            echo ""
            if ! ask_yn "Попробовать ещё раз?" "y"; then
                break
            fi
        fi
    done

    echo ""
    ok "Готово. Отключите X4 от USB."
}

main "$@"
