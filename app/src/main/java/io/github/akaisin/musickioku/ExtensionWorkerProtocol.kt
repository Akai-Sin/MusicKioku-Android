package io.github.akaisin.musickioku

/** Fixed diagnostic protocol; no arbitrary code, paths or metadata.
 * Request and reply are correlated by a fresh client nonce. */
internal object ExtensionWorkerProtocol {
    const val VERSION=1
    const val TIMEOUT_MS=5000L
    const val NONCE="nonce"
    const val PROTOCOL="protocol"
    const val REGISTER=3
    const val REGISTER_REPLY=4
    const val INVOKE_TEST=5
    const val INVOKE_TEST_REPLY=6
    const val SCRIPT="script"
    const val SCRIPT_SHA="scriptSha256"
    const val RESULT="diagnosticResult"
    const val CANCEL=7
    const val STORAGE="storageSnapshot"
    const val SETTINGS="settingsSnapshot"
    const val SETTINGS_WRITE="settingsWrite"
    const val SETTING_EVENT="settingEvent"
    const val MAX_STORAGE_FRAME=4+2*64*1024
    const val REPORT_BYTES=4
    private val noncePattern=Regex("[0-9a-f]{32}")
    fun valid(version:Int,nonce:String?):Boolean=
        version==VERSION&&nonce!=null&&noncePattern.matches(nonce)

    data class Session(val nonce:String,val version:Int=VERSION){
        init{require(valid(version,nonce))}
        fun accepts(version:Int,nonce:String?,sendingUid:Int,reportedUid:Int,hostUid:Int,flags:Int):Boolean =
            valid(version,nonce)&&this.version==version&&this.nonce==nonce&&
                sendingUid==reportedUid&&ExtensionIsolationPolicy.verified(hostUid,reportedUid,flags)
    }

    /** A consumed request cannot be replayed; only one outstanding job.
     * Owner confines calls to one thread. */
    class Gate {
        private var pending:Session?=null
        fun begin(session:Session):Boolean{
            if(pending!=null)return false
            pending=session
            return true
        }
        fun finish(session:Session):Boolean{
            if(pending!=session)return false
            pending=null
            return true
        }
        fun cancel(session:Session):Boolean=finish(session)
    }
}
