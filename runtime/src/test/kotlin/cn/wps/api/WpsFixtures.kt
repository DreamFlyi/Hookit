package cn.wps.api

/** Test doubles for the privilege DTOs, mirroring the obfuscated field layout of the real build. */
class MerchandisesInfo {
    @JvmField var a: Long = 0
    @JvmField var b: MutableList<Merchandise>? = null

    class Merchandise {
        @JvmField var a: String? = null
        @JvmField var b: String? = null
        @JvmField var c: String? = null
        @JvmField var d: Long = 0
        @JvmField var e: Long = 0
    }
}

class PrivilegeListener {
    @JvmField var succeeded: Any? = null
    @JvmField var failure: String? = null
    fun b(value: Any?) { succeeded = value }
    fun onFailed(code: Int, message: String?) { failure = message }
}

class Privilege {
    @JvmField var a: Long = 0
    @JvmField var b: Long = 0
    @JvmField var c: Boolean = false
    @JvmField var d: Long = 0
    @JvmField var e: Boolean = false
}

class CacheData {
    @JvmField var b: Any? = null
}
