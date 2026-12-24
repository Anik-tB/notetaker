package com.anik.notetaker.scan

import android.app.Activity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning

/**
 * Shared launcher for Google ML Kit Document Scanner configured in BASE mode:
 * ML Kit handles camera viewfinder, torch, gallery import, edge detection, and perspective warp,
 * while NoteTaker's OpenCV [ScanEngine] handles all CamScanner-grade lighting & enhancement.
 */
object ScanFlow {
    fun launch(
        activity: Activity,
        launcher: ActivityResultLauncher<IntentSenderRequest>,
        onUnavailable: (Throwable) -> Unit,
    ) {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(100)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_BASE)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener { launcher.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener(onUnavailable)
    }
}
