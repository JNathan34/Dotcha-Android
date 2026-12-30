package uk.plexpoint.dotcha

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon

/** Only static, manifest-backed aliases can represent an app in the drawer.
 * An optional launcher-pinned shortcut can use the full locally rendered bitmap. */
internal class PetLauncher(private val app: DotchaApp) {
    private val packages = app.packageManager
    private val shortcuts = app.getSystemService(ShortcutManager::class.java)
    private val prefix = MainActivity::class.java.name.substringBeforeLast('.')
    private val original = ComponentName(app.packageName, "$prefix.MainActivity")
    private val pinId = "dotcha.picture"

    fun target(picture: DotPicture): ComponentName {
        if (!picture.matchIcon || !picture.builtIn ||
            (picture.shape == PetShape.Classic && picture.tint == DotTint.Original)) return original
        return ComponentName(app.packageName, "$prefix.icons.pet_" + PetIcon.suffix(picture.shape, picture.tint))
    }

    @Suppress("DEPRECATION") // Keep both PM lookups on the same int-flag overload.
    fun enabled(): Set<ComponentName> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
        return packages.queryIntentActivities(intent, 0)
            .mapNotNull { it.activityInfo }
            .filter { it.packageName == app.packageName && it.targetActivity == MainActivity::class.java.name }
            .map { ComponentName(it.packageName, it.name) }.toSet()
    }

    @Suppress("DEPRECATION")
    fun apply(picture: DotPicture): Boolean = runCatching {
        val target = target(picture)
        val active = enabled()
        if (active == setOf(target)) return true
        val descriptor = packages.getActivityInfo(target, PackageManager.MATCH_DISABLED_COMPONENTS)
        check(descriptor.targetActivity == MainActivity::class.java.name && descriptor.exported)
        // API 33+ changes the complete set in one transaction. Do not kill the
        // process, replace the activity, or interrupt a glasses foreground service.
        val changes = (active + target).map { name ->
            PackageManager.ComponentEnabledSetting(name,
                if (name == target) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP)
        }
        packages.setComponentEnabledSettings(changes)
        app.shortcuts()
        true
    }.getOrDefault(false)

    fun canPin() = runCatching { shortcuts.isRequestPinShortcutSupported }.getOrDefault(false)
    fun pinned() = runCatching { shortcuts.pinnedShortcuts.any { it.id == pinId } }.getOrDefault(false)

    fun syncShortcut(image: Bitmap, request: Boolean): Boolean = runCatching {
        val update = pinned()
        if (!update && !request) return true
        val intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val shortcut = ShortcutInfo.Builder(app, pinId)
            .setShortLabel(app.getString(R.string.app_name))
            .setIntent(intent)
            .setIcon(Icon.createWithAdaptiveBitmap(image))
        enabled().singleOrNull()?.let(shortcut::setActivity)
        if (update) shortcuts.updateShortcuts(listOf(shortcut.build()))
        else canPin() && shortcuts.requestPinShortcut(shortcut.build(), null)
    }.getOrDefault(false)
}
