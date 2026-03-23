package com.qleex.users

import com.qleex.users.dto.DataExportDto
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Component
class DataExportSerializer(
    private val objectMapper: ObjectMapper,
) {

    fun serializeToZip(dto: DataExportDto): ByteArray {
        val json = objectMapper.writeValueAsBytes(dto)
        ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("export.json"))
                zos.write(json)
                zos.closeEntry()
            }
            return baos.toByteArray()
        }
    }
}
