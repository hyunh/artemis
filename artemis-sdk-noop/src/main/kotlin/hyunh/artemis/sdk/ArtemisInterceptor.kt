package hyunh.artemis.sdk

import okhttp3.Interceptor
import okhttp3.Response

/** OkHttp 인터셉터의 no-op 구현. 요청을 그대로 통과시키고 아무것도 기록하지 않는다. */
class ArtemisInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
}
