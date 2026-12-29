package com.xteink.flasher.flash

import com.xteink.flasher.esp.EspCommand
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

class FirmwareValidationTest {
    private fun image(chip: EspChip, size: Int = 24) = ByteArray(size).apply {
        this[0] = 0xE9.toByte()
        this[12] = chip.imageId.toByte()
    }

    private fun tableFromCsv(file: String): ByteArray {
        val lines = requireNotNull(javaClass.getResourceAsStream("/partitions/$file"))
            .bufferedReader().use { it.readLines() }.filter { it.isNotBlank() && !it.startsWith("#") }
        val table = ByteArray(0x1000) { 0xFF.toByte() }
        val buf = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        val subtypes = mapOf("nvs" to 2, "ota" to 0, "ota_0" to 0x10, "ota_1" to 0x11, "littlefs" to 0x83, "spiffs" to 0x82, "coredump" to 3)
        lines.forEachIndexed { index, line ->
            val field = line.split(",")
            val i = index * 32
            buf.putShort(i, 0x50AA.toShort())
            buf.put(i+2, (if (field[1] == "app") 0 else 1).toByte())
            buf.put(i+3, subtypes.getValue(field[2]).toByte())
            buf.putInt(i+4, field[3].removePrefix("0x").toInt(16))
            buf.putInt(i+8, field[4].removePrefix("0x").toInt(16))
            buf.putInt(i+28, 0)
        }
        val marker = lines.size * 32
        buf.putShort(marker, 0xEBEB.toShort())
        val digest = MessageDigest.getInstance("MD5").digest(table.copyOfRange(0, marker))
        digest.copyInto(table, marker + 16)
        return table
    }

    @Test fun modelGeometry() {
        for (profile in listOf(FlashProfile.X3, FlashProfile.X4)) {
            assertEquals(0x650000, profile.slotAddress(1))
            assertEquals(0x640000, profile.appSlotSize)
            assertEquals(EspChip.C3, profile.chip)
        }
        for (profile in listOf(FlashProfile.X4_CLASSIC, FlashProfile.X4_PRO)) {
            assertEquals(0x10000, profile.slotAddress(0))
            assertEquals(0x7F0000, profile.slotAddress(1))
            assertEquals(0x7E0000, profile.appSlotSize)
            assertEquals(0xFD0000, profile.slotAddress(1) + profile.appSlotSize)
        }
    }

    @Test fun chipDetection() {
        for (magic in listOf(0x6921506FL, 0x1B31506FL, 0x4881606FL, 0x4361606FL)) {
            assertEquals(EspChip.C3, EspChip.fromMagic(magic))
        }
        assertEquals(EspChip.S3, EspChip.fromMagic(9))
        assertNull(EspChip.fromMagic(0))
    }

    @Test fun suppliedTables() {
        val classic = tableFromCsv("X4Classic_partition-table.csv")
        val pro = tableFromCsv("X4Pro_partition-table.csv")
        assertArrayEquals(classic, pro)
        FirmwareValidation.partitionTable(classic, FlashProfile.X4_CLASSIC)
        FirmwareValidation.partitionTable(pro, FlashProfile.X4_PRO)
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.partitionTable(pro, FlashProfile.X4)
        }
    }

    @Test fun legacyC3Table() {
        val table = tableFromCsv("X4C3_documented-layout.csv")
        FirmwareValidation.partitionTable(table, FlashProfile.X3)
        FirmwareValidation.partitionTable(table, FlashProfile.X4)
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.partitionTable(table, FlashProfile.X4_PRO)
        }
    }

    @Test fun wrongChipAndOversizeRejected() {
        FirmwareValidation.image(image(EspChip.S3), FlashProfile.X4_PRO, 0x7E0000, "app")
        FirmwareValidation.image(image(EspChip.C3), FlashProfile.X4, 0x640000, "app")
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.image(image(EspChip.C3), FlashProfile.X4_PRO, 0x7E0000, "app")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.image(image(EspChip.S3, 0x7E0001), FlashProfile.X4_PRO, 0x7E0000, "app")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.fullImage(ByteArray(1), FlashProfile.X4_PRO)
        }
    }

    @Test fun corruptTableRejected() {
        val table = tableFromCsv("X4Pro_partition-table.csv")
        table[15] = 0
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.partitionTable(table, FlashProfile.X4_PRO)
        }
    }

    @Test fun romPackets() {
        assertEquals(20, EspCommand.buildFlashBeginPayload(1024, 1, 1024, 0).size)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), EspCommand.buildFlashEndPayload(0))
        assertArrayEquals(byteArrayOf(1, 0, 0, 0), EspCommand.buildFlashEndPayload(1))
        assertNull(EspCommand.parseResponse(byteArrayOf(0, 8, 2, 0, 0, 0, 0, 0, 0, 0)))
        assertTrue(EspCommand.parseResponse(byteArrayOf(1, 8, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0))!!.success)
    }

    @Test fun otaSecondSector() {
        val ota = OtadataBuilder.build(0)
        OtadataBuilder.build(1).copyOfRange(0, 32).copyInto(ota, 0x1000)
        assertEquals(1, OtadataBuilder.parse(ota).activeSlot)
        ota[0x1000 + 28] = (ota[0x1000 + 28].toInt() xor 1).toByte()
        assertEquals(0, OtadataBuilder.parse(ota).activeSlot)
    }
}
