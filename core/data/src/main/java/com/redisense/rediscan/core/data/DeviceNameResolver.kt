package com.redisense.rediscan.core.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

enum class DeviceFormFactor {
    PHONE,
    FOLDABLE,
    TABLET,
}

private val EXACT_MODEL_NAMES = mapOf(
    "SM-F976B" to "Galaxy Z Fold8 Ultra",
    "SM-A556E" to "Galaxy A55 5G",
    "LM-G850EMW" to "LG G8X ThinQ",
    "LM-G850UM" to "LG G8X ThinQ",
    "LM-G850QM" to "LG G8X ThinQ",
    "LM-G850" to "LG G8X ThinQ",
)

private val PREFIX_MODEL_NAMES = listOf(
    "SM-F976" to "Galaxy Z Fold8 Ultra",
    "SM-F956" to "Galaxy Z Fold6",
    "SM-F946" to "Galaxy Z Fold5",
    "SM-F936" to "Galaxy Z Fold4",
    "SM-F926" to "Galaxy Z Fold3",
    "SM-F741" to "Galaxy Z Flip6",
    "SM-F731" to "Galaxy Z Flip5",
    "SM-F721" to "Galaxy Z Flip4",
    "SM-F711" to "Galaxy Z Flip3",
    "SM-S938" to "Galaxy S25 Ultra",
    "SM-S936" to "Galaxy S25+",
    "SM-S931" to "Galaxy S25",
    "SM-S928" to "Galaxy S24 Ultra",
    "SM-S926" to "Galaxy S24+",
    "SM-S921" to "Galaxy S24",
    "SM-S721" to "Galaxy S24 FE",
    "SM-S918" to "Galaxy S23 Ultra",
    "SM-S916" to "Galaxy S23+",
    "SM-S911" to "Galaxy S23",
    "SM-A556" to "Galaxy A55 5G",
    "SM-A546" to "Galaxy A54 5G",
    "SM-A356" to "Galaxy A35 5G",
    "SM-A705" to "Galaxy A70",
    "LM-G850" to "LG G8X ThinQ",
    "LM-G820" to "LG G8 ThinQ",
    "LM-V600" to "LG V60 ThinQ",
)

fun resolveProductNameFromModel(model: String?): String? {
    val trimmed = model?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val upper = trimmed.uppercase()
    EXACT_MODEL_NAMES[upper]?.let { return it }
    PREFIX_MODEL_NAMES.firstOrNull { (prefix, _) -> upper.startsWith(prefix) }?.let { return it.second }
    return null
}

fun resolveDeviceDisplayName(
    marketName: String?,
    model: String?,
    settingsDeviceName: String?,
): String {
    marketName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    resolveProductNameFromModel(model)?.let { return it }
    settingsDeviceName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return model?.trim()?.takeIf { it.isNotEmpty() } ?: "Android Device"
}

private fun readSystemProperty(key: String): String? = runCatching {
    val cls = Class.forName("android.os.SystemProperties")
    val method = cls.getMethod("get", String::class.java, String::class.java)
    (method.invoke(null, key, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
}.getOrNull()

fun resolveDeviceDisplayName(context: Context): String {
    val marketName = readSystemProperty("ro.product.marketname")
        ?: readSystemProperty("ro.config.marketing_name")
    val settingsName = runCatching {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    }.getOrNull()
    return resolveDeviceDisplayName(
        marketName = marketName,
        model = Build.MODEL,
        settingsDeviceName = settingsName,
    )
}

fun inferDeviceFormFactor(displayName: String, deviceType: String? = null): DeviceFormFactor {
    when (deviceType?.lowercase()) {
        "foldable" -> return DeviceFormFactor.FOLDABLE
        "tablet" -> return DeviceFormFactor.TABLET
    }
    val lower = displayName.lowercase()
    if (lower.contains("fold") || lower.contains("flip") || lower.startsWith("sm-f")) {
        return DeviceFormFactor.FOLDABLE
    }
    if (lower.contains("tablet") || lower.contains(" tab ") || lower.endsWith(" tab") ||
        lower.contains("galaxy tab") || lower.contains("ipad") || lower.contains("pad ") ||
        lower.startsWith("sm-x") || lower.startsWith("sm-t")
    ) {
        return DeviceFormFactor.TABLET
    }
    return DeviceFormFactor.PHONE
}

fun resolveDeviceType(context: Context, displayName: String = resolveDeviceDisplayName(context)): String {
    val hasHinge = runCatching {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
    }.getOrDefault(false)
    if (hasHinge) return "foldable"
    val inferred = inferDeviceFormFactor(displayName)
    if (inferred == DeviceFormFactor.FOLDABLE) return "foldable"
    val sw = runCatching { context.resources.configuration.smallestScreenWidthDp }.getOrDefault(0)
    if (sw >= 600) return "tablet"
    return "phone"
}
