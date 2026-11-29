package com.vishnu.hub

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/** Chupke se ek photo (preview ke bina). Service foreground mein ho tabhi camera milta hai. */
class Cam(private val context: Context, private val owner: LifecycleOwner) {
    val dir: File get() = (context.getExternalFilesDir("captures") ?: File(context.filesDir, "captures")).also { it.mkdirs() }

    suspend fun capture(front: Boolean): File? = withContext(Dispatchers.Main) {
        try {
            val provider = suspendCancellableCoroutine<ProcessCameraProvider> { c ->
                val f = ProcessCameraProvider.getInstance(context)
                f.addListener({ c.resume(f.get()) }, ContextCompat.getMainExecutor(context))
            }
            val cap = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
            provider.unbindAll()
            provider.bindToLifecycle(owner, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, cap)
            // Camera ko 700 ms do taaki exposure set ho jaye.
            kotlinx.coroutines.delay(700)
            val file = File(dir, "${if (front) "front" else "rear"}_${System.currentTimeMillis()}.jpg")
            val ok = suspendCancellableCoroutine<Boolean> { c ->
                cap.takePicture(
                    ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(context),
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(r: ImageCapture.OutputFileResults) { c.resume(true) }
                        override fun onError(e: ImageCaptureException) { c.resume(false) }
                    },
                )
            }
            provider.unbindAll()
            if (ok) file else null
        } catch (e: Exception) { null }
    }
}
