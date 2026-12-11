package cn.wpsx.module.communication.vas.service

/**
 * Test double for the host's async identity interface.
 *
 * The real one exposes both `onSucceed(String)` and `onFailed(String)`, which is exactly why the
 * runtime resolves the callback by interface + method name instead of "the single-argument method".
 */
class IPrivilegeAssembly {
    interface IdentityCallback {
        fun onSucceed(value: String?)
        fun onFailed(message: String?)
    }
}
