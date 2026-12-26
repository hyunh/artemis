package hyunh.artemis.sdk

import hyunh.artemis.sdk.internal.NetworkCapture
import okhttp3.Interceptor
import okhttp3.Response

/**
 * OkHttp interceptor that sends the app's HTTP requests and responses to the Artemis Host.
 *
 * ```
 * OkHttpClient.Builder()
 *     .addInterceptor(ArtemisInterceptor())
 *     .build()
 * ```
 *
 * Add it with `addInterceptor`. That way requests that fail before connecting (DNS failures, etc.) are recorded too,
 * and bodies are seen decompressed. In exchange, headers OkHttp adds later (such as `Cookie` from a CookieJar) are not
 * visible. Add it after other application interceptors, so the headers they add (auth tokens, etc.) are visible too.
 *
 * While not connected to the Host, or when the `network` setting is off, it records nothing and passes requests
 * through unchanged. Even while capturing, it does not change what the app sends or receives.
 *
 * Things to know about capturing:
 * - The request body is copied from the bytes passing through as OkHttp actually sends it. The app's `writeTo` is not
 *   called separately, so one-shot bodies still work as before. As a result, a request appears in the Host only after
 *   its body has been fully sent.
 * - Bodies the Host cannot display, such as images, video and audio, are not included; only their size is sent.
 * - A response is shown as finished in the Host when the app reads its body to the end or closes it.
 */
public class ArtemisInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        NetworkCapture.intercept(chain, Artemis.collector, Artemis.settings)
}
