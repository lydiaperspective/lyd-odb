package com.lyd.odb

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupArchiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val vehicle = "fbf0664f-64da-4d35-9055-138ba9990dcd"
    private fun payload(): Map<String, File> = listOf("preferences.json", "vehicle_registry.json", "logs/drive-1.csv",
        "vehicles/$vehicle/maintenance/records.json", "vehicles/$vehicle/maintenance/photos/fbf0664f-64da-4d35-9055-138ba9990dcd.jpg")
        .associateWith { name -> tmp.newFile().apply { writeText("sample $name") } }

    @Test fun completeArchiveRoundTripsDefaultAndOtherVehicleData() {
        val files = payload()
        val zip = tmp.newFile("complete.zip")
        zip.outputStream().use { BackupArchive.write(it, files) }
        val target = tmp.newFolder()
        assertEquals(files.keys, BackupArchive.unpack(zip, target))
        files.forEach { (path, original) -> assertArrayEquals(original.readBytes(), File(target, path).readBytes()) }
    }
    @Test fun archiveRejectsUnexpectedPaths() {
        listOf("../secrets.xml", "/logs/drive-1.csv", "logs/../drive-1.csv", "vehicles/../../preferences.json",
            "vehicles/$vehicle/../../logs/drive-1.csv", "maintenance/photos/not-a-uuid.jpg", "vehicles/$vehicle/preferences.json").forEach {
            assertFalse(it, BackupArchive.isAllowed(it))
        }
        val zip = tmp.newFile("malicious.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("../evil")); out.write(42); out.closeEntry()
        }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.unpack(zip, tmp.newFolder()) }
    }
    @Test fun checksumDetectsAlteredPayloadEvenWithValidZipCrc() {
        val files = payload()
        val zip = tmp.newFile("original.zip")
        zip.outputStream().use { BackupArchive.write(it, files) }
        val changed = tmp.newFile("modified.zip")
        ZipFile(zip).use { src ->
            ZipOutputStream(changed.outputStream()).use { out ->
                val entries = src.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val data = src.getInputStream(entry).use { it.readBytes() }
                    if (entry.name == "logs/drive-1.csv") data[0] = (data[0].toInt() xor 1).toByte()
                    out.putNextEntry(ZipEntry(entry.name)); out.write(data); out.closeEntry()
                }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.unpack(changed, tmp.newFolder()) }
    }
    @Test fun vehicleNamespacesPreserveLegacyDataAndIsolateOtherVehicle() {
        assertEquals("obd_settings", vehiclePreferenceName("obd_settings", DEFAULT_VEHICLE_ID))
        assertEquals("", vehicleRelativeRoot(DEFAULT_VEHICLE_ID))
        assertEquals("obd_settings_$vehicle", vehiclePreferenceName("obd_settings", vehicle))
        assertEquals("vehicles/$vehicle", vehicleRelativeRoot(vehicle))
        assertThrows(IllegalArgumentException::class.java) { vehicleRelativeRoot("../logs") }
    }
}
