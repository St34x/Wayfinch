// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
@file:Suppress("TooManyFunctions") // shim: mirrors the upstream base class

package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.g2driver.NativeNotificationConfig
import app.hudcompanion.g2driver.NativeNotificationStatus
import app.hudcompanion.g2driver.PhotoRequest

@Suppress("LongParameterList") // mirrors the upstream SceneElement constructor
class SceneElement(
    val id: String,
    val type: String,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val text: String?,
    val data: String?,
    val border: Int,
    val radius: Int,
    val change: String,
    val contentHash: String,
)

@Suppress("LongParameterList") // mirrors the upstream SceneFrame constructor
class SceneFrame(
    val appId: String,
    val epoch: Int,
    val replay: Boolean,
    val elements: List<SceneElement>,
    val removed: List<String>,
)

/** Base class of the vendored driver: every member is open with an empty default, G2 overrides what it implements. */
open class SGCManager {
    @JvmField var type: String = ""

    @JvmField var hasMic: Boolean = false

    open fun setMicEnabled(enabled: Boolean) {}

    open fun sortMicRanking(list: MutableList<String>): MutableList<String> = list

    open fun requestPhoto(request: PhotoRequest) {}

    open fun startStream(message: MutableMap<String, Any>) {}

    open fun stopStream() {}

    open fun sendStreamKeepAlive(message: MutableMap<String, Any>) {}

    open fun startVideoRecording(
        requestId: String,
        save: Boolean,
        sound: Boolean,
    ) {}

    open fun stopVideoRecording(requestId: String) {}

    open fun sendButtonPhotoSettings() {}

    open fun sendButtonVideoRecordingSettings() {}

    open fun sendButtonMaxRecordingTime() {}

    open fun sendCameraFovSetting() {}

    open fun setBrightness(
        level: Int,
        autoMode: Boolean,
    ) {}

    open fun clearDisplay() {}

    open fun sendText(text: String) {}

    open fun sendTextWall(text: String) {}

    open fun sendDoubleTextWall(
        top: String,
        bottom: String,
    ) {}

    @Suppress("LongParameterList") // mirrors the G2.kt override SGCManager.displayBitmap
    open fun displayBitmap(
        base64ImageData: String,
        x: Int?,
        y: Int?,
        width: Int?,
        height: Int?,
    ): Boolean = false

    @Suppress("LongParameterList") // mirrors the G2.kt override SGCManager.sendPositionedText
    open fun sendPositionedText(
        text: String,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        borderWidth: Int,
        borderRadius: Int,
    ) {
    }

    @Suppress("LongParameterList") // mirrors the G2.kt override SGCManager.drawLayoutBitmap
    open fun drawLayoutBitmap(
        base64ImageData: String,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        elementId: String,
        layoutId: String?,
    ): Boolean = false

    @Suppress("LongParameterList") // mirrors the G2.kt override SGCManager.drawLayoutText
    open fun drawLayoutText(
        text: String,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        borderWidth: Int,
        borderRadius: Int,
        elementId: String,
        layoutId: String?,
    ) {}

    open fun removeLayoutElement(
        elementId: String,
        layoutId: String?,
    ) {}

    open fun applySceneFrame(frame: SceneFrame) {}

    open fun onSceneReplay(appId: String) {}

    open fun clearSceneElements(elementIds: List<String>) {}

    open fun showDashboard() {}

    open fun setDashboardPosition(
        height: Int,
        depth: Int,
    ) {}

    open fun setDashboardHeightOnly(height: Int) {}

    open fun setDashboardDepthOnly(depth: Int) {}

    open fun setDashboardMenu(items: List<Map<String, Any>>) {}

    open fun sendCalendarEvents(events: List<Map<String, Any>>) {}

    open fun sendDashboardDisplaySettings() {}

    open suspend fun showNotificationsPanel() {}

    open fun sendPhoneNotification(notification: Map<String, Any>) {}

    open fun configureNativeNotifications(config: NativeNotificationConfig) {}

    open fun getNativeNotificationStatus() = NativeNotificationStatus()

    open fun connectController() {}

    open fun disconnectController() {}

    open fun setHeadUpAngle(angle: Int) {}

    open suspend fun setImuEnabled(enabled: Boolean) {}

    open fun getBatteryStatus() {}

    open fun setSilentMode(enabled: Boolean) {}

    open fun exit() {}

    open fun sendShutdown() {}

    open fun sendReboot() {}

    @Suppress("LongParameterList") // mirrors the G2.kt override SGCManager.sendRgbLedControl
    open fun sendRgbLedControl(
        requestId: String,
        packageName: String?,
        action: String,
        color: String?,
        onDurationMs: Int,
        offDurationMs: Int,
        count: Int,
    ) {}

    open fun disconnect() {}

    open fun forget() {}

    open fun findCompatibleDevices() {}

    open fun stopScan() {}

    open fun connectById(id: String) {}

    open fun getConnectedBluetoothName(): String = ""

    open fun cleanup() {}

    open fun ping() {}

    open fun dbg1() {}

    open fun dbg2() {}

    open fun requestWifiScan(scanId: String?) {}

    open fun sendWifiCredentials(
        ssid: String,
        password: String,
    ) {}

    open fun forgetWifiNetwork(ssid: String) {}

    open fun sendHotspotState(enabled: Boolean) {}

    open fun sendSetSystemTime(timestampMs: Long) {}

    open fun sendUserEmailToGlasses(email: String) {}

    open fun sendIncidentId(
        incidentId: String,
        apiBaseUrl: String?,
    ) {}

    open fun queryGalleryStatus() {}

    open fun sendGalleryMode() {}

    open fun requestVersionInfo() {}
}
