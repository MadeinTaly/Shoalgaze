package com.h96.hwstream

/** Esegue un comando come root. Il `su` AOSP del box non ha `-c`: si passa l'uid e poi il comando. */
fun su(vararg cmd: String): Process =
    Runtime.getRuntime().exec(arrayOf("/system/xbin/su", "0", *cmd))
