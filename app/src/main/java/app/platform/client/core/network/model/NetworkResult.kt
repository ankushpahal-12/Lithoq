package app.platform.client.core.network.model

/**
 * Sovereign Typed Network Result Wrapper.
 */
sealed class NetworkResult<out T> {

    /**
     * Successful request with decoded payload data.
     */
    data class Success<out T>(val data: T) : NetworkResult<T>()

    /**
     * All recoverable and non-recoverable network failure variants.
     */
    sealed class Failure : NetworkResult<Nothing>() {
        abstract val message: String
        open val correlationId: String? = null

        /**
         * Standard HTTP 4xx or 5xx error returned by the Spring Boot backend.
         */
        data class HttpError(
            val code: Int,
            val rawError: String?,
            override val message: String,
            override val correlationId: String? = null
        ) : Failure()

        /**
         * Device has no internet connection, or connection dropped mid-call.
         */
        object NoConnection : Failure() {
            override val message: String get() = "No internet connection. Please check your network and try again."
        }

        /**
         * Low-level socket timeout, SSL exception, or I/O failure.
         */
        data class NetworkError(
            val exception: Throwable,
            override val correlationId: String? = null
        ) : Failure() {
            override val message: String get() = exception.localizedMessage ?: "A network error occurred."
        }

        /**
         * HTTP 429 received from RateLimitFilter.
         */
        data class RateLimited(
            val retryAfterSeconds: Long?,
            override val correlationId: String? = null
        ) : Failure() {
            override val message: String get() = "Rate limited. Please retry after ${retryAfterSeconds ?: 60} seconds."
        }

        /**
         * HTTP 403 hardware revocation ("HARDWARE_PERMANENTLY_REVOKED").
         */
        data class SecurityViolation(
            val reason: String,
            override val correlationId: String? = null
        ) : Failure() {
            override val message: String get() = "Security violation: $reason"
        }

        /**
         * HTTP 401 unrecoverable session expiry (refresh token expired/revoked).
         */
        object SessionExpired : Failure() {
            override val message: String get() = "Session expired. Please log in again."
        }
    }

    /**
     * Helper to retrieve data or null.
     */
    fun getOrNull(): T? = when (this) {
        is Success -> data
        is Failure -> null
    }

    inline fun onSuccess(action: (T) -> Unit): NetworkResult<T> {
        if (this is Success) action(data)
        return this
    }

    inline fun onFailure(action: (Failure) -> Unit): NetworkResult<T> {
        if (this is Failure) action(this)
        return this
    }
}
