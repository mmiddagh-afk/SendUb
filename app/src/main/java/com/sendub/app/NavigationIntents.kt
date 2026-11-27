package com.sendub.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri

import android.os.Build
import android.provider.Settings

object NavigationIntents {
    fun launch(context: Context, payload: NavigationPayload): Boolean {
        if (!payload.isValid()) return false
        val prefs = context.getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        val target = if (payload.lat != null && payload.lng != null) "${payload.lat},${payload.lng}" else Uri.encode(payload.query)
        val requested = when (prefs.getString("preferred_map", "chooser")) {
            "maps" -> Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$target&mode=d")).setPackage("com.google.android.apps.maps")
            "waze" -> Intent(Intent.ACTION_VIEW, Uri.parse(if (payload.lat != null) "waze://?ll=$target&navigate=yes" else "waze://?q=$target&navigate=yes")).setPackage("com.waze")
            else -> null
        }
        if (requested != null && requested.resolveActivity(context.packageManager) != null && start(context, requested)) return true
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$target"))
        val external = context.packageManager.queryIntentActivities(geo, 0)
            .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            .filter { it.packageName != context.packageName }.distinct()
        if (external.isEmpty()) return false
        // Every offered intent is explicit; SendUb can never become the map fallback.
        val explicit = external.map { geo.cloneFilter().setComponent(it) }
        val chooser = Intent.createChooser(explicit.first(), "Abrir destino en un mapa").apply {
            if (explicit.size > 1) putExtra(Intent.EXTRA_INITIAL_INTENTS, explicit.drop(1).toTypedArray())
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, SenderInterceptorActivity::class.java)))
        }
        return start(context, chooser)
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: Exception) {
        false
    }

    fun openAppDefaultsSettings(context: Context, packageName: String): Boolean {
        if (packageName == context.packageName) {
            @Suppress("DEPRECATION")
            try { context.packageManager.clearPackagePreferredActivities(packageName) } catch (_: Exception) {}
        }
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:$packageName"))
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        }
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: Exception) { false }
}
