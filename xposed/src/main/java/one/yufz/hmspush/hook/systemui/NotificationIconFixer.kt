package one.yufz.hmspush.hook.systemui

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.service.notification.StatusBarNotification
import de.robv.android.xposed.XposedHelpers
import one.yufz.hmspush.common.IconData.Companion.scaleForNotification
import one.yufz.hmspush.hook.XLog
import java.util.concurrent.ConcurrentHashMap

/**
 * SystemUI-side notification icon pipeline, applied to every notification
 * at row inflation time. It is a functional reimplementation of NoticeFix
 * (https://github.com/xudazhu1/NoticeFix, AGPL-3.0; reimplemented from
 * scratch, no code or assets copied):
 *
 * - The custom-icon master switch gates everything: off means neither
 *   this pipeline nor the HMS-side IconHandler replaces any icon.
 * - With the master switch on, an app covered by a per-app custom icon
 *   or by the icon library (the HMS icon subscription) gets that icon on
 *   both its own notifications and its HMS push notifications, custom
 *   first, library second. The strategy switches and "do not handle"
 *   flags do not gate a covered app.
 * - An app covered by neither keeps its default icon untouched; there
 *   is no automatic monochrome conversion.
 *
 * Data comes from the module app through its content provider (see
 * [NoticeFixData]); when it is unavailable the notification is left
 * exactly as it was. Everything is best-effort: any failure is logged
 * and must never break SystemUI.
 */
object NotificationIconFixer {
    private const val TAG = "NotificationIconFixer"

    /**
     * Packages whose replacement icon must be shown with its original
     * colours instead of the system's silhouette treatment.
     *
     * Android renders every notification small icon as a tinted
     * silhouette: the shade header applies an SRC_ATOP colour filter
     * (Notification.Builder.processSmallIconColor) and the status bar
     * applies a colour-matrix filter (StatusBarIconView), both of
     * which keep only the icon's alpha channel. A replacement bitmap
     * that is multicoloured or has an opaque background (a typical
     * picked app icon) degenerates into a solid blob under that
     * treatment, so replacing mSmallIcon alone is invisible. This is
     * the display half of NoticeFix's "show coloured icons" feature;
     * [HookSystemUI] consults this set to enable coloured display for
     * exactly the packages listed here (header tint skipped, status-bar
     * icon views tagged `icon_is_pre_L`). Single-colour silhouettes on
     * a transparent background are NOT listed: the native tinted
     * rendering is what they are designed for.
     */
    private val coloredDisplayPackages: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Last seen state of the Custom Notification Icon master switch,
     * refreshed from every snapshot [fix] loads. The display hooks
     * consult it through [isColoredDisplay], so turning the master
     * switch off stops the coloured-display treatment as well.
     */
    @Volatile
    private var masterEnabled = true

    fun isColoredDisplay(packageName: String?): Boolean =
        masterEnabled && packageName != null && coloredDisplayPackages.contains(packageName)

    private fun registerDisplayMode(packageName: String, bitmap: Bitmap) {
        val colored = needsColoredDisplay(bitmap)
        if (colored) {
            coloredDisplayPackages.add(packageName)
        } else {
            coloredDisplayPackages.remove(packageName)
        }
        XLog.d(TAG, "display mode for $packageName: ${if (colored) "colored" else "silhouette"}")
    }

    /**
     * A replacement bitmap needs coloured display when the silhouette
     * treatment would destroy it: either it is (nearly) fully opaque,
     * so tinting fills the whole square, or its opaque pixels use more
     * than one colour. A single-colour glyph on transparency renders
     * correctly as a tinted silhouette and returns false.
     */
    private fun needsColoredDisplay(bitmap: Bitmap): Boolean {
        val sample = if (bitmap.width > 64 || bitmap.height > 64) {
            Bitmap.createScaledBitmap(bitmap, 64, 64, true)
        } else {
            bitmap
        }
        val pixels = IntArray(sample.width * sample.height)
        sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
        var opaque = 0
        val colors = HashSet<Int>()
        for (pixel in pixels) {
            if (Color.alpha(pixel) > 128) {
                opaque++
                colors.add(
                    (Color.red(pixel) shr 4 shl 8) or (Color.green(pixel) shr 4 shl 4) or
                        (Color.blue(pixel) shr 4),
                )
                if (colors.size > 1) return true
            }
        }
        if (opaque == 0) return false
        return opaque.toDouble() / pixels.size > 0.98
    }

    fun fix(context: Context, sbn: StatusBarNotification) {
        try {
            fixInternal(context, sbn)
        } catch (t: Throwable) {
            XLog.e(TAG, "fix failed for ${sbn.packageName}", t)
        }
    }

    private fun fixInternal(context: Context, sbn: StatusBarNotification) {
        val packageName = sbn.packageName ?: return
        val notification = sbn.notification ?: return

        val snapshot = NoticeFixData.load(context)
        if (snapshot == null) {
            XLog.d(TAG, "no NoticeFix data (provider unavailable?) for $packageName, leaving icon untouched")
            return
        }
        masterEnabled = snapshot.masterEnabled
        if (!snapshot.masterEnabled) {
            XLog.d(TAG, "skip $packageName: custom notification icon master switch is off")
            return
        }
        val custom = snapshot.customs[packageName]
        XLog.d(
            TAG,
            "check $packageName opPkg=${sbn.opPkg} custom=${custom != null} " +
                "customIcon=${custom?.iconBase64 != null} noHandle=${custom?.noHandle}",
        )

        if (notification.smallIcon == null) {
            XLog.d(TAG, "skip $packageName: notification has no small icon")
            return
        }

        // Covered apps get their icon on own and HMS push notifications
        // alike, custom first and library second; the strategy switches
        // and "do not handle" flags do not gate a covered app.
        val customBitmap = custom?.decodeBitmap()
        if (customBitmap != null) {
            setSmallIcon(notification, Icon.createWithBitmap(customBitmap))
            registerDisplayMode(packageName, customBitmap)
            XLog.d(TAG, "applied custom icon for $packageName")
            return
        }
        if (custom?.iconBase64 != null) {
            XLog.d(TAG, "custom icon for $packageName failed to decode, falling through to library")
        }

        // The icon library is the HMS icon subscription (the one managed
        // on the icon page): a single library for HMS push and SystemUI
        // notifications, matching the HMS-side IconHandler.
        val libIcons = HmsIconLibraryClient.loadIcons(context)
        val libIcon = libIcons[packageName]
        if (libIcon != null) {
            // Icon resources belong to the posting app; load them with its context.
            val iconContext = runCatching {
                context.createPackageContext(packageName, Context.CONTEXT_IGNORE_SECURITY)
            }.getOrNull() ?: context
            val scaled = libIcon.scaleForNotification(iconContext)
            setSmallIcon(notification, Icon.createWithBitmap(scaled.iconBitmap))
            registerDisplayMode(packageName, scaled.iconBitmap)
            libIcon.iconColor?.let { notification.color = it }
            XLog.d(TAG, "applied library icon for $packageName")
            return
        }

        // Covered by neither custom nor library: keep the default icon.
        XLog.d(TAG, "no custom or library icon for $packageName (${libIcons.size} library icons loaded), keeping default")
    }

    private fun setSmallIcon(notification: Notification, icon: Icon) {
        XposedHelpers.setObjectField(notification, "mSmallIcon", icon)
    }

}
