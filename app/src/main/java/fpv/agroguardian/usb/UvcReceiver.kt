package fpv.agroguardian.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.serenegiant.usb.USBMonitor
import com.serenegiant.usb.UVCCamera
import fpv.agroguardian.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the USB video receiver is doing, for the video screen and the status screen. */
sealed interface UsbVideoState {
    data object NoDevice : UsbVideoState
    data class WaitingPermission(val deviceName: String) : UsbVideoState
    data class Opening(val deviceName: String) : UsbVideoState
    data class Streaming(val deviceName: String, val width: Int, val height: Int, val format: String) : UsbVideoState
    data class Failed(val message: String) : UsbVideoState
}

/**
 * Shows the video of a 5.8 GHz FPV receiver that plugs into the phone over USB-OTG and presents
 * itself as a UVC webcam (Eachine ROTG01/ROTG02, Skydroid and similar).
 *
 * Decoding runs in the native `libuvc` from the AndroidUSBCamera project. The library's own
 * permission helper (`USBMonitor.register`) breaks on Android 14+, so this class handles device
 * discovery and the USB permission itself, safely:
 *  - the permission PendingIntent is explicit (package set) and the receiver is NOT exported, so no
 *    other app can forge a "permission granted" broadcast;
 *  - camera calls run on a dedicated thread, never on the main thread.
 */
class UvcReceiver(context: Context) {
    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val permissionAction = "${appContext.packageName}.USB_PERMISSION"

    private val _state = MutableStateFlow<UsbVideoState>(UsbVideoState.NoDevice)
    val state: StateFlow<UsbVideoState> = _state.asStateFlow()

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var monitor: USBMonitor? = null
    private var camera: UVCCamera? = null
    private var controlBlock: USBMonitor.UsbControlBlock? = null
    private var surface: SurfaceTexture? = null
    private var receiverRegistered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                permissionAction -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    // Trust the system's answer only for a video device we asked about.
                    if (device != null && granted && usbManager.hasPermission(device) && isVideoDevice(device)) {
                        open(device)
                    } else {
                        _state.value = UsbVideoState.Failed("Permiso USB denegado")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (device != null && isVideoDevice(device)) connect(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (device != null && device.deviceName == controlBlock?.deviceName) {
                    closeCamera()
                    _state.value = UsbVideoState.NoDevice
                }
            }
        }
    }

    /** Starts showing video on [texture] as soon as a receiver is plugged in and allowed. */
    fun start(texture: SurfaceTexture) {
        surface = texture
        if (thread == null) {
            thread = HandlerThread("uvc-camera").also { it.start() }
            handler = Handler(thread!!.looper)
        }
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(permissionAction)
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
        val device = findVideoDevice()
        if (device == null) _state.value = UsbVideoState.NoDevice else connect(device)
    }

    /** Stops the preview and releases the USB device and the camera thread. */
    fun stop() {
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
        val worker = handler
        if (worker != null) {
            worker.post {
                releaseOnWorker()
                runCatching { monitor?.destroy() }
                monitor = null
            }
            thread?.quitSafely()
        }
        thread = null
        handler = null
        surface = null
        if (_state.value !is UsbVideoState.Failed) _state.value = UsbVideoState.NoDevice
    }

    fun findVideoDevice(): UsbDevice? = usbManager.deviceList.values.firstOrNull(::isVideoDevice)

    private fun connect(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            open(device)
        } else {
            _state.value = UsbVideoState.WaitingPermission(device.productName ?: device.deviceName)
            val intent = Intent(permissionAction).setPackage(appContext.packageName)
            // The system adds EXTRA_DEVICE/EXTRA_PERMISSION_GRANTED, so the intent must be mutable;
            // it is explicit (package set), which Android 14+ requires for mutable PendingIntents.
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            usbManager.requestPermission(device, PendingIntent.getBroadcast(appContext, 0, intent, flags))
        }
    }

    private fun open(device: UsbDevice) {
        val worker = handler ?: return
        val name = device.productName ?: device.deviceName
        _state.value = UsbVideoState.Opening(name)
        worker.post {
            try {
                releaseOnWorker()
                val texture = surface ?: return@post
                val usbMonitor = monitor ?: USBMonitor(appContext, NoOpListener).also { monitor = it }
                val block = usbMonitor.openDevice(device)
                val uvc = UVCCamera()
                uvc.open(block)
                val (width, height, format) = configurePreview(uvc)
                uvc.setPreviewTexture(texture)
                uvc.startPreview()
                camera = uvc
                controlBlock = block
                _state.value = UsbVideoState.Streaming(name, width, height, format)
            } catch (missingNative: UnsatisfiedLinkError) {
                _state.value = UsbVideoState.Failed("Este teléfono no es compatible (se requiere ARM)")
            } catch (error: Exception) {
                log("Could not open UVC device", error)
                releaseOnWorker()
                _state.value = UsbVideoState.Failed("No se pudo abrir el receptor: ${error.message ?: "error USB"}")
            }
        }
    }

    /**
     * Analog FPV receivers usually offer 640×480 or 720×480 (NTSC) / 720×576 (PAL), in YUYV and
     * sometimes MJPEG. Prefer those sizes; MJPEG first because it needs less USB bandwidth.
     */
    private fun configurePreview(uvc: UVCCamera): Triple<Int, Int, String> {
        val sizes = runCatching { uvc.supportedSizeList }.getOrNull().orEmpty()
        val preferred = listOf(720 to 480, 720 to 576, 640 to 480)
        val candidates = (preferred + sizes.map { it.width to it.height }).distinct()
        for ((width, height) in candidates) {
            for ((format, label) in listOf(UVCCamera.FRAME_FORMAT_MJPEG to "MJPEG", UVCCamera.FRAME_FORMAT_YUYV to "YUYV")) {
                try {
                    uvc.setPreviewSize(width, height, format)
                    return Triple(width, height, label)
                } catch (unsupported: IllegalArgumentException) {
                    // Try the next size/format combination.
                }
            }
        }
        throw IllegalStateException("El receptor no ofrece un formato de vídeo compatible")
    }

    private fun closeCamera() {
        handler?.post { releaseOnWorker() }
    }

    private fun releaseOnWorker() {
        camera?.let { uvc ->
            runCatching { uvc.stopPreview() }
            runCatching { uvc.close() }
            runCatching { uvc.destroy() }
        }
        camera = null
        runCatching { controlBlock?.close() }
        controlBlock = null
    }

    /** True for devices exposing a USB Video Class interface. */
    private fun isVideoDevice(device: UsbDevice): Boolean =
        device.deviceClass == UsbConstants.USB_CLASS_VIDEO ||
            (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }

    private fun log(message: String, error: Throwable) {
        if (BuildConfig.DEBUG) Log.w("UvcReceiver", message, error)
    }

    /** The library requires a listener; device events are handled by [receiver] instead. */
    private object NoOpListener : USBMonitor.OnDeviceConnectListener {
        override fun onAttach(device: UsbDevice?) = Unit
        override fun onDetach(device: UsbDevice?) = Unit
        override fun onConnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?, createNew: Boolean) = Unit
        override fun onDisconnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) = Unit
        override fun onCancel(device: UsbDevice?) = Unit
    }
}
