package com.sasch.cameragps.heif;

import android.graphics.Bitmap;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Software HEVC decoding; independent of the device's MediaCodec implementations. */
public final class HeifDecoder {
    static { System.loadLibrary("alpha_heif"); }

    private HeifDecoder() {}

    private static Bitmap createBitmap(int width, int height) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        return bitmap;
    }

    public static native Bitmap decodeFile(String path, long memoryBudget, BooleanSupplier cancelled) throws IOException;

    /** Receives how many tiles of a grid image the decoder has finished. */
    public interface TileProgressListener {
        void onTilesDecoded(int decoded, int total);
    }

    /** The same decode, additionally reporting tile progress; for tests of cancellation mid-decode. */
    public static native Bitmap decodeFileObservingProgress(String path, long memoryBudget,
            BooleanSupplier cancelled, TileProgressListener progress) throws IOException;

    public static native Bitmap decodeThumbnail(byte[] encoded, long memoryBudget) throws IOException;

    public static native Bitmap decodePreview(byte[] encoded, long memoryBudget) throws IOException;

    public static native byte[] readExif(String path) throws IOException;
}
