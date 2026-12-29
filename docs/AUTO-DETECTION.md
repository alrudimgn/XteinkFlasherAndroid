# Automatic reader identification (development)

The connection screen defaults to Auto detect. Before attaching SPI flash, the ROM loader is entered and the actual chip is identified. On ESP32-S3 only, two READ_REG calls read the first eight bytes of BLOCK_USR_DATA, from read-only eFuse shadow registers 0x6000707C and 0x60007080. The app decodes little-endian ASCII. It does not retrieve the full serial number, execute a RAM stub, or program eFuse, flash, or GPIOs.

Observed factory serial prefixes (not a complete OEM registry):

| Prefix | Candidate |
|---|---|
| X4BB02CN | X4 Classic |
| X4CB02EN | X4 Pro |
| X4CB02CN | X4 Pro |

The known prefix selects the profile, but the firmware write confirmation still asks the user to verify the exact model. Unknown, erased, read-protected or unsupported prefixes require manual selection from models matching the ROM chip. C3 model choice remains manual. A known conflicting prefix blocks flash operations. Never classify a missing touch controller as Classic.

## Hardware research (not yet a physical probe)
- X4 Pro uses Goodix GT911 on I2C SDA39/SCL38, typically address 0x5D (alternate 0x14), register 0x8140 for product ID. Touch power GPIO2 active low, reset GPIO4, interrupt GPIO10.
- Pro frontlight outputs GPIO8/GPIO9. On Classic, GPIO2, GPIO8 and GPIO9 are user buttons; GPIO10 is e-paper reset. Do not copy the Pro reset/power/PWM sequence to an unknown board.
- Classic model in EInkXT-Emu includes QMI8658 at 0x6B; WHO_AM_I at 0x00 returns 0x05. Presence is only corroborating until physical variants are tested.
- Stock Pro NVS user_config lightBri/lightCT/lightOn and hw_calib lightDS are additional firmware/setting hints, not immutable model identity. No NVS parser or hardware diagnostic code is enabled by this checkpoint.

## Sources
- EInkXT-Emu: https://github.com/evoll/EInkXT-Emu/blob/a378a9259bc9195c7cf98f3e89c5b455c655af67/hw/xtensa/esp32s3.c
- X4 Pro real-device measurements and eFuse dump: https://github.com/kycube/x4pro-emu/blob/7df1a46360e16ab9b1165f883572020dbf84b7c9/docs/hardware.md and docs/device/efuse-dump.txt (prefix only used).
- Classic CN prefix: https://github.com/crosspoint-reader/crosspoint-tools/issues/56
- Pro CN prefix: https://github.com/crosspoint-reader/crosspoint-reader/issues/4441
- ESP-IDF read register definitions: https://github.com/espressif/esp-idf/blob/v5.4.2/components/soc/esp32s3/register/soc/efuse_reg.h
- Independent board wiring: https://github.com/tuya/TuyaOpen/blob/master/boards/ESP32/XTEINK_X4_PRO/board_config.h
- FreeInk SDK Classic and Pro board documents: https://github.com/Free-Ink/freeink-sdk/tree/45ec66f3e790ed4dff5e0d17ba3063cb96605009/docs

Acceptance: on an actual Classic and Pro connect with auto mode, compare detected prefix to the label (only first eight chars), verify chosen model, disconnect without writing, repeat with unknown/empty prefix and manual selection. Then test app-mode flash with a verified backup. No physical device testing performed yet.
