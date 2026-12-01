package com.fivegmag.a5gmsmediastreamhandler.service

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * The package that runs the Media Session Handler for a Media Stream Handler. How the two are packaged is not specified by 3GPP; this is an
 * implementation choice. The Media Session Handler is either embedded in the application that also holds this library (its library module is a
 * dependency of the application, so the Messenger service is in the application's own package), or it is the standalone application.
 * The own package is used when it contains the Messenger service, else the standalone package. An explicit package overrides both.
 */
object MediaSessionHandlerPackage {
    /** The package of the standalone Media Session Handler application */
    const val STANDALONE_PACKAGE = "com.fivegmag.a5gmsmediasessionhandler"

    /** The Messenger service class of the Media Session Handler, the same in the embedded library and in the standalone application */
    const val SERVICE_CLASS = "com.fivegmag.a5gmsmediasessionhandler.service.MediaSessionHandlerMessengerService"

    /** [explicitPackage] when given, else the package of [context] when the Media Session Handler is embedded in it, else the standalone package */
    fun resolve(context: Context, explicitPackage: String? = null): String {
        if (!explicitPackage.isNullOrEmpty()) return explicitPackage
        return if (isEmbedded(context)) context.packageName else STANDALONE_PACKAGE
    }

    /** Whether the application of [context] contains the Messenger service of the Media Session Handler (the library is embedded) */
    fun isEmbedded(context: Context): Boolean = try {
        @Suppress("DEPRECATION")
        context.packageManager.getServiceInfo(ComponentName(context.packageName, SERVICE_CLASS), 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
