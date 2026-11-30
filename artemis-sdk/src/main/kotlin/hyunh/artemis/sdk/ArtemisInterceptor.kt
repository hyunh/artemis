package hyunh.artemis.sdk

import hyunh.artemis.sdk.internal.NetworkCapture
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
 * 다른 application 인터셉터보다 뒤에 추가한다. 그래야 그 인터셉터들이 붙인 헤더(인증 토큰 등)도 보인다.
 *
 * Host와 연결되지 않은 동안이나 `network` 설정이 꺼져 있으면 아무것도 기록하지 않고 요청을 그대로
 * 통과시킨다. 수집할 때도 앱이 보내고 받는 내용은 바꾸지 않는다.
 *
 * 수집할 때 알아 둘 점:
 * - 요청 바디는 OkHttp가 실제로 보낼 때 지나가는 바이트를 복사한다. 앱의 `writeTo`를 따로 부르지 않으므로
 *   한 번만 쓸 수 있는 바디도 원래대로 동작한다. 그래서 요청은 바디를 다 보낸 뒤에 Host에 나타난다.
 * - 이미지·영상·오디오처럼 Host가 내용을 보여줄 수 없는 바디는 담지 않고 크기만 보낸다.
 * - 응답은 앱이 바디를 끝까지 읽거나 닫을 때 Host에 끝난 것으로 표시된다.
 */
class ArtemisInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        NetworkCapture.intercept(chain, Artemis.collector, Artemis.settings)
}
