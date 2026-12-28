package io.github.muqadarali.offlinesearch.index

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment

/** Permission checks shared by UI, App startup and workers. */
fun hasMediaPermission(ctx: Context): Boolean {
    val ok = ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    if (ok) return true
    return ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
}

fun hasAllFiles(ctx: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true

/**
 * Enough access to index: either all-files (universal file search) or at least media read.
 * Media-only mode still indexes photos/videos and OCRs images.
 */
fun isGranted(ctx: Context): Boolean = hasMediaPermission(ctx) || hasAllFiles(ctx)
