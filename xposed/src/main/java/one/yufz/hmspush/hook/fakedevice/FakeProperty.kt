package one.yufz.hmspush.hook.fakedevice

import android.os.Build
import one.yufz.hmspush.hook.XLog
import one.yufz.xposed.*
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "FakeProperties"

enum class Property(val entry: Pair<String, String>) {
    EMUI_API("ro.build.hw_emui_api_level" to "21"),
    EMUI_VERSION("ro.build.version.emui" to "EmotionUI_8.0.0"),
    BRAND("ro.product.brand" to "Huawei"),
    MANUFACTURER("ro.product.manufacturer" to "HUAWEI"),
    MIUI_VERSION("ro.miui.ui.version.name" to "");

    val key: String
        get() = entry.first

    val value: String
        get() = entry.second
}


fun fakeProperty(property: Property, overrideValue: String) = fakeProperty(Pair(property.key, overrideValue))

fun fakeAllBuildInProperties() = fakeProperty(*Property.values().map { it.entry }.toTypedArray())

fun fakeProperty(vararg properties: Property) {
    fakeProperty(*properties.map { it.entry }.toTypedArray())
}

private val propertyMap: MutableMap<String, String> = HashMap()
private val hooked = AtomicBoolean(false)

fun fakeProperty(vararg properties: Pair<String, String>) {
    propertyMap.putAll(properties)

    if (propertyMap.containsKey(Property.BRAND.key)) {
        setBuildField("BRAND", propertyMap[Property.BRAND.key])
    }

    if (propertyMap.containsKey(Property.MANUFACTURER.key)) {
        setBuildField("MANUFACTURER", propertyMap[Property.MANUFACTURER.key])
    }

    if (propertyMap.containsKey("ro.product.model")) {
        setBuildField("MODEL", propertyMap["ro.product.model"])
    }

    if (propertyMap.containsKey("ro.build.display.id")) {
        setBuildField("DISPLAY", propertyMap["ro.build.display.id"])
    }

    if (propertyMap.containsKey("ro.build.user")) {
        setBuildField("USER", propertyMap["ro.build.user"])
    }

    if (hooked.getAndSet(true)) return

    val classSystemProperties = Build::class.java.classLoader.findClass("android.os.SystemProperties")

    val callback: HookContext.() -> Unit = {
        doBefore {
            val key = args[0] as String
            propertyMap[key]?.let {
                result = it
            }
        }
    }

    classSystemProperties.hookMethod("get", String::class.java, callback = callback)
    classSystemProperties.hookMethod("get", String::class.java, String::class.java, callback = callback)

    Runtime::class.java.hookMethod("exec", String::class.java) {
        doBefore {
            val cmd = args[0] as String
            if (cmd.startsWith("getprop")) {
                val key = cmd.removePrefix("getprop").trim()
                propertyMap[key]?.let {
                    XLog.d(TAG, "hook getprop $key")
                    args[0] = "echo $it"
                }
            }
        }
    }
}

/**
 * Build.* are public static final fields: on Android 17 reflective
 * Field.set throws IllegalAccessException, which used to abort
 * fakeProperty() before the SystemProperties/Runtime.exec hooks below
 * were installed. Try reflection first, fall back to Unsafe, and never
 * throw: a single field failing must not take the rest down with it.
 */
private fun setBuildField(name: String, value: String?) {
    runCatching {
        Build::class.java[name] = value
    }.onFailure {
        runCatching {
            val field = Build::class.java.getDeclaredField(name)
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val unsafe = unsafeClass.getDeclaredField("theUnsafe")
                .apply { isAccessible = true }.get(null)
            val base = unsafeClass.getMethod("staticFieldBase", Field::class.java)
                .invoke(unsafe, field)
            val offset = unsafeClass.getMethod("staticFieldOffset", Field::class.java)
                .invoke(unsafe, field) as Long
            unsafeClass.getMethod(
                "putObject",
                Any::class.java,
                Long::class.javaPrimitiveType,
                Any::class.java
            ).invoke(unsafe, base, offset, value)
        }.onFailure { e ->
            XLog.d(TAG, "setBuildField $name failed, continuing: $e")
        }
    }
}
