package hyunh.artemis.sdk

import okhttp3.Interceptor
import okhttp3.Response

/**
 * 앱의 HTTP 요청·응답을 Artemis Host로 보내는 OkHttp 인터셉터.
 *
 * ```
 * OkHttpClient.Builder()
 *     .addInterceptor(ArtemisInterceptor())
 *     .build()
 * ```
 *
 * `addInterceptor`로 추가한다. 그래야 연결 전에 실패한 요청(DNS 실패 등)도 기록되고, 압축이 풀린
 * 바디를 본다. 대신 OkHttp가 나중에 붙이는 헤더(CookieJar의 `Cookie` 등)는 보이지 않는다.
 *
 * Host와 연결되지 않은 동안에는 아무것도 기록하지 않고 요청을 그대로 통과시킨다.
 * 지금은 수집을 구현하지 않아 늘 그대로 통과시킨다.
 */
class ArtemisInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
}
