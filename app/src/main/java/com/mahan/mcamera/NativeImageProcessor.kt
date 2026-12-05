package com.mahan.mcamera

import android.graphics.Bitmap

/**
 * Small native image-processing layer.
 * Kotlin owns the Android camera/UI; C++ handles pixel processing.
 */
object NativeImageProcessor {
    init {
        System.loadLibrary("mcamera")
    }

    external fun enhanceBitmap(bitmap: Bitmap): Boolean
}
