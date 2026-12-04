package hyunh.artemis.core

/**
 * SDK가 기기에서 여는 abstract 소켓의 이름. `artemis_<패키지명>_<사용자 ID>`다.
 *
 * abstract 소켓 이름은 기기 전역이다. 같은 앱이 여러 사용자 공간(듀얼 메신저, 업무 프로필)에서 함께 돌거나 계측한
 * 앱이 여럿이어도 이름이 겹치지 않도록 패키지명과 사용자 ID를 넣는다. Host는 이 접두로 시작하는 소켓을 열거해 대상
 * 목록을 만들고, 이름에서 패키지명과 사용자 ID를 읽어 보여준다. 같은 앱의 여러 프로세스는 이름이 같아 먼저 연 하나만
 * 대상이 된다.
 *
 * @property packageName 패키지명. 이름이 길어 잘렸으면 앞부분만 있다
 * @property userId Android 사용자 ID. 주 사용자는 0이다
 */
data class SocketName(val packageName: String, val userId: Int) {
    /** 소켓 이름. 길이 상한을 넘으면 패키지명을 뒤에서 잘라 맞춘다. */
    val value: String
        get() {
            val suffix = "_$userId"
            val room = MAX_LENGTH - PREFIX.length - suffix.length
            return PREFIX + packageName.take(room.coerceAtLeast(0)) + suffix
        }

    companion object {
        /** Artemis 소켓 이름의 접두. */
        const val PREFIX: String = "artemis_"

        /**
         * 이름의 최대 길이. Unix 소켓 주소(108바이트)에서 abstract 이름 앞의 NUL 한 바이트를 빼고 여유를 둔다.
         * 패키지명은 ASCII라 글자 수가 바이트 수다.
         */
        const val MAX_LENGTH: Int = 100

        /** Android에서 UID로부터 사용자 ID를 얻는 단위(`UserHandle.PER_USER_RANGE`). */
        const val PER_USER_RANGE: Int = 100_000

        /** 앱 UID로 이 앱의 소켓 이름을 만든다. */
        fun forUid(packageName: String, uid: Int): SocketName = SocketName(packageName, uid / PER_USER_RANGE)

        /** Artemis 소켓 이름이면 패키지명과 사용자 ID를 읽는다. 아니면 `null`. 패키지명에 `_`가 있어도 된다. */
        fun parse(name: String): SocketName? {
            if (!name.startsWith(PREFIX)) return null
            val rest = name.removePrefix(PREFIX)
            val separator = rest.lastIndexOf('_')
            if (separator <= 0) return null
            val userId = rest.substring(separator + 1).takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()
                ?: return null
            return SocketName(rest.substring(0, separator), userId)
        }
    }
}
