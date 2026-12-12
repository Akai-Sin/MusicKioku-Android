package io.github.akaisin.musickioku

/** Only fixed diagnostic codes cross the process boundary at this stage. */
internal object ExtensionIsolationPolicy {
    const val PROBE=1
    const val REPLY=2
    const val VM_OK=1
    const val INTERNET_DENIED=2
    const val EXPECTED_FLAGS=VM_OK or INTERNET_DENIED
    fun verified(hostUid:Int,workerUid:Int,flags:Int):Boolean =
        hostUid>0&&workerUid>0&&workerUid!=hostUid&&flags==EXPECTED_FLAGS
}
