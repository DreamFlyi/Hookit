package cn.com.langeasy.LangEasyLexis.bean

/** Matches the real `Privileges$Privilege` shape: public no-arg constructor, private fields. */
class Privileges {
    class Privilege {
        private var begin_time: Long = 0
        private var expire_date: Long = 0
        private var granted: Int = 0
        private var trial: Int = 0
        private var user_type: Int = 0
        private var collins_user_type: Int = 0

        fun getExpireDate() = expire_date
        fun isGranted() = granted == 1
        fun isTrial() = trial == 1
        fun getUserType() = user_type
        fun setExpire_date(value: Long) { expire_date = value }
        fun setBegin_time(value: Long) { begin_time = value }
        fun setIsGranted(value: Int) { granted = value }
    }
}
