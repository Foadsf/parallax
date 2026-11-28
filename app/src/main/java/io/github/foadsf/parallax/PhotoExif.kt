package io.github.foadsf.parallax

import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Tags an export copy. The original stays in the sensor coordinates used by reconstruction. */
internal fun writePhotoExif(file: File, camera: ScanCamera?, image: ScanImage?, focalMm: Float?) {
    ExifInterface(file).apply {
        setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
        setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
        if (camera != null) {
            val orientation = when (camera.sensorOrientation) {
                0 -> ExifInterface.ORIENTATION_NORMAL
                90 -> ExifInterface.ORIENTATION_ROTATE_90
                180 -> ExifInterface.ORIENTATION_ROTATE_180
                270 -> ExifInterface.ORIENTATION_ROTATE_270
                else -> ExifInterface.ORIENTATION_UNDEFINED
            }
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            val intr = camera.intr
            if (intr.fx > 0 && intr.fy > 0 && intr.width > 0 && intr.height > 0) {
                // Match the captured stream's diagonal field of view to a 36 x 24 mm frame.
                val equivalent = hypot(36.0, 24.0) / hypot(intr.width / intr.fx, intr.height / intr.fy)
                if (equivalent in 1.0..65535.0) {
                    setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, equivalent.roundToInt().toString())
                }
            }
        }
        focalMm?.takeIf { it.isFinite() && it > 0 }?.let {
            setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 1000).roundToInt()}/1000")
        }
        image?.exposureNs?.takeIf { it > 0 }?.let {
            setAttribute(ExifInterface.TAG_EXPOSURE_TIME, "$it/1000000000")
        }
        image?.iso?.takeIf { it in 1..65535 }?.let {
            setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.toString())
        }
        saveAttributes()
    }
}
