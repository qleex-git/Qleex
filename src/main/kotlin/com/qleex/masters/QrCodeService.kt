package com.qleex.masters

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.client.j2se.MatrixToImageWriter
import com.qleex.masters.entity.MasterProfile
import com.qleex.notifications.content.DeepLinkBuilder
import org.springframework.stereotype.Service
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

@Service
class QrCodeService(private val deepLinkBuilder: DeepLinkBuilder) {

    fun generateQrPng(profile: MasterProfile, size: Int = 300): ByteArray {
        // T2.3 — encode the canonical SHARE url (/m/{slug}?source=shared), matching the FE share card,
        // so a scan opens the valid by-slug page AND is attributed to BookingSource.SHARED. (Was
        // masterProfileUrl → /masters/{slug}, which is the by-id route + carried no source attribution.)
        val url = deepLinkBuilder.masterShareUrl(
            requireNotNull(profile.id) { "QR requested for a transient MasterProfile" },
            profile.slug,
        )
        val hints = mapOf<EncodeHintType, Any>(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1,
        )
        val matrix = MultiFormatWriter().encode(url, BarcodeFormat.QR_CODE, size, size, hints)
        val image = MatrixToImageWriter.toBufferedImage(matrix)
        val baos = ByteArrayOutputStream()
        ImageIO.write(image, "PNG", baos)
        return baos.toByteArray()
    }
}
