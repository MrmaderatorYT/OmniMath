package com.ccs.omnimath;

import android.graphics.Bitmap;

import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/** Writes Android bitmaps as PNG files with a standards-compliant 300 DPI pHYs chunk. */
final class PngExporter {

    private static final int PNG_HEADER_AND_IHDR_BYTES = 33;
    // 300 pixels/inch / 0.0254 meters/inch, rounded to the nearest integer.
    private static final int PIXELS_PER_METER_300_DPI = 11_811;

    private PngExporter() {}

    static void write300Dpi(@NonNull Bitmap bitmap, @NonNull OutputStream destination)
            throws IOException {
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded)) {
            throw new IOException("Android PNG encoder failed");
        }
        byte[] png = encoded.toByteArray();
        if (png.length < PNG_HEADER_AND_IHDR_BYTES) {
            throw new IOException("PNG encoder returned incomplete data");
        }

        destination.write(png, 0, PNG_HEADER_AND_IHDR_BYTES);
        writePhysicalPixelChunk(destination);
        destination.write(png, PNG_HEADER_AND_IHDR_BYTES,
                png.length - PNG_HEADER_AND_IHDR_BYTES);
        destination.flush();
    }

    private static void writePhysicalPixelChunk(OutputStream destination) throws IOException {
        byte[] type = "pHYs".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream payloadBuffer = new ByteArrayOutputStream(9);
        DataOutputStream payload = new DataOutputStream(payloadBuffer);
        payload.writeInt(PIXELS_PER_METER_300_DPI);
        payload.writeInt(PIXELS_PER_METER_300_DPI);
        payload.writeByte(1); // Unit is meters.
        payload.flush();
        byte[] data = payloadBuffer.toByteArray();

        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(data);

        DataOutputStream output = new DataOutputStream(destination);
        output.writeInt(data.length);
        output.write(type);
        output.write(data);
        output.writeInt((int) crc.getValue());
    }
}
