package com.approok.security.utils;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OtpQrCodeTest {
    @Test
    void generatedPngRoundTripsTheSuppliedQrText() throws Exception {
        String text = "AppRook QR fixture";
        var image = ImageIO.read(new ByteArrayInputStream(UtilOTP.generateQRCode(text)));

        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)));
        assertEquals(text, new QRCodeReader().decode(bitmap).getText());
    }
}
