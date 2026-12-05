package app.platform.client.core.network.factory

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit

/**
 * High-Performance Kotlinx Serialization Retrofit Factory.
 *
 * Configures zero-reflection JSON encoding/decoding and binds
 * the hardened OkHttpClient to the base API URL.
 */
object RetrofitFactory {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        coerceInputValues = true
    }

    /**
     * Builds a Retrofit instance ready to instantiate IdentityApiService.
     */
    fun create(
        baseUrl: String,
        okHttpClient: OkHttpClient
    ): Retrofit {
        val contentType = "application/json".toMediaType()

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    /**
     * Convenience helper to create a strongly typed service directly.
     */
    inline fun <reified T> createService(
        baseUrl: String,
        okHttpClient: OkHttpClient
    ): T {
        return create(baseUrl, okHttpClient).create(T::class.java)
    }
}