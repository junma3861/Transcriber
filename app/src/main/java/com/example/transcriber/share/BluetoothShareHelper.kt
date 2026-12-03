package com.example.transcriber.share

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File

object BluetoothShareHelper {

    sealed interface ShareOutcome {
        data class LaunchedBluetooth(val fileName: String) : ShareOutcome
        data class LaunchedChooser(val fileName: String) : ShareOutcome
        data class Failed(val reason: String) : ShareOutcome
    }

    fun getShareUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

    fun shareEncryptedFileViaBluetooth(
        context: Context,
        file: File,
        preferSystemChooser: Boolean = false
    ): ShareOutcome {
        val uri = getShareUri(context, file)
        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        if (!preferSystemChooser) {
            val btPackage = findBluetoothSharePackage(context.packageManager, baseIntent)
            if (btPackage != null) {
                val directBtIntent = Intent(baseIntent).apply {
                    setPackage(btPackage)
                }
                try {
                    context.startActivity(directBtIntent)
                    return ShareOutcome.LaunchedBluetooth(file.name)
                } catch (_: ActivityNotFoundException) {
                    // Fall through to system share chooser
                } catch (_: SecurityException) {
                    // Fall through to system share chooser
                }
            }
        }

        return try {
            val chooser = Intent.createChooser(baseIntent, "Send encrypted transcript via Bluetooth").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(chooser)
            ShareOutcome.LaunchedChooser(file.name)
        } catch (e: Exception) {
            ShareOutcome.Failed(e.message ?: "Unable to open Bluetooth or share sheet.")
        }
    }

    private fun findBluetoothSharePackage(pm: PackageManager, intent: Intent): String? {
        val matches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return matches
            .mapNotNull { it.activityInfo?.packageName }
            .firstOrNull { pkg ->
                pkg.equals("com.android.bluetooth", ignoreCase = true) ||
                    pkg.equals("com.google.android.bluetooth", ignoreCase = true) ||
                    pkg.contains("bluetooth", ignoreCase = true)
            }
    }
}
