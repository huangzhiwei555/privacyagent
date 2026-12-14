package com.privacy.agent.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory

object StepImageLoader {

    fun decodeThumbnail(path: String, sampleSize: Int = 4): Bitmap? {
        if (path.isBlank()) return null
        return runCatching {
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize.coerceAtLeast(1)
            }
            BitmapFactory.decodeFile(path, options)
        }.getOrNull()
    }

    fun decode(path: String, maxSide: Int = 1440): Bitmap? {
        if (path.isBlank()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sampleSize = 1
            while (
                bounds.outWidth / sampleSize > maxSide ||
                bounds.outHeight / sampleSize > maxSide
            ) {
                sampleSize *= 2
            }

            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply { inSampleSize = sampleSize }
            )
        }.getOrNull()
    }
}
