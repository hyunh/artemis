package hyunh.artemis.sdk.internal

/** SDK 동작 설정의 불변 스냅샷. 수집 경로는 매번 [SettingsStore.current]를 읽는다. */
internal data class Settings(
    val network: Boolean = true,
    val layout: Boolean = true,
    val maxBodyBytes: Long = DEFAULT_MAX_BODY_BYTES,
    /** 소문자로 정규화한 헤더 이름. */
    val maskedHeaders: Set<String> = DEFAULT_MASKED_HEADERS,
) {
    fun isMasked(headerName: String): Boolean = headerName.lowercase() in maskedHeaders

    companion object {
        /**
         * 바디 상한 기본값(4MiB). 바디 하나에 담을 수 있는 최대치와 같아, 설정하지 않아도 일반적인 API 응답은
         * 잘리지 않는다. 더 큰 바디(파일 다운로드 등)는 앞부분만 보낸다.
         */
        const val DEFAULT_MAX_BODY_BYTES: Long = 4L * 1024 * 1024

        /** 기본으로 가리는 헤더. 마스킹은 켜는 옵션이 아니라 기본으로 적용되고 사용자가 해제한다. */
        val DEFAULT_MASKED_HEADERS: Set<String> = setOf("authorization", "cookie", "set-cookie", "proxy-authorization")

        /** 가린 헤더 값 대신 보내는 문자열. 원래 값의 길이 등 특성이 드러나지 않도록 늘 같은 값이다. */
        const val MASKED_VALUE: String = "<masked>"
    }
}

/** 현재 설정. 설정 변경은 드물고 읽기는 요청마다 일어나므로, 불변 스냅샷을 통째로 바꿔 끼운다. */
internal class SettingsStore {
    @Volatile var current: Settings = Settings()
}
