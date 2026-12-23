package com.h96.hwstream

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log

/** Preparazione del device USB prima che libuvc ([UvcNative]) ne diventi l'unico proprietario. */
object UvcControl {
    private const val TAG = "HwStream"
    private const val ACTION_USB_PERMISSION = "com.h96.hwstream.USB_PERMISSION"

    /** Prima camera UVC collegata (classe video). Testata su 045e:8888. */
    fun findCamera(um: UsbManager): UsbDevice? = um.deviceList.values.firstOrNull { d ->
        (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }
    }

    /** Test sh: il device sysfs `$d` e' la camera (vid/pid in hex a 4 cifre)? */
    fun sysfsMatch(d: UsbDevice) =
        "[ \"\$(cat \$d/idVendor 2>/dev/null)\" = \"%04x\" ] && [ \"\$(cat \$d/idProduct 2>/dev/null)\" = \"%04x\" ]"
            .format(d.vendorId, d.productId)

    fun requestPermission(ctx: Context, um: UsbManager, dev: UsbDevice) {
        // Android 12+: serve FLAG_MUTABLE (il sistema inietta l'esito) + Intent esplicito
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = PendingIntent.getBroadcast(
            ctx, 0,
            Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or mutable
        )
        um.requestPermission(dev, intent)
        Log.i(TAG, "permesso USB richiesto per la camera UVC")
    }

    /**
     * Stacca uvcvideo dalla camera via root: finche' il kernel (o il cameraserver) possiede la
     * VideoControl, i control transfer su ep0 tornano -1. Idempotente.
     */
    fun unbindKernelDriver(ctx: Context) {
        val cam = findCamera(ctx.getSystemService(UsbManager::class.java)) ?: return
        val script =
            "for d in /sys/bus/usb/devices/*; do " +
            "${sysfsMatch(cam)} || continue; " +
            "for i in \$d/*:*.*; do " +
            "drv=\$(basename \$(readlink \$i/driver 2>/dev/null) 2>/dev/null); " +
            "if [ \"\$drv\" = \"uvcvideo\" ]; then " +
            "echo -n \$(basename \$i) > /sys/bus/usb/drivers/uvcvideo/unbind 2>/dev/null; " +
            "echo unbound \$(basename \$i); fi; " +
            "done; done; echo UNBIND_DONE"
        try {
            val p = su("sh", "-c", script)
            val out = p.inputStream.bufferedReader().readText().trim()
            val err = p.errorStream.bufferedReader().readText().trim()
            p.waitFor()
            Log.i(TAG, "unbindKernelDriver: out=[$out] err=[$err]")
            Thread.sleep(300)   // il kernel deve completare il detach prima di riaprire ep0
        } catch (e: Exception) {
            Log.w(TAG, "unbindKernelDriver fallito (niente root?): ${e.message}")
        }
    }
}
