package hyunh.artemis.sdk

import okhttp3.Interceptor
import okhttp3.Response

/** No-op implementation of the OkHttp interceptor. Passes requests through unchanged and records nothing. */
public class ArtemisInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
}
