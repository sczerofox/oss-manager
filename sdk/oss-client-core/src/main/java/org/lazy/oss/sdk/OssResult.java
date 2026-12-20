package org.lazy.oss.sdk;

import java.util.function.Function;

/**
 * Result wrapper. Exactly one of {@code data} or {@code error} is meaningful.
 */
public final class OssResult<T> {
    private final boolean ok;
    private final T data;
    private final OssError error;

    private OssResult(boolean ok, T data, OssError error) {
        this.ok = ok;
        this.data = data;
        this.error = error;
    }

    public static <T> OssResult<T> ok(T data) {
        return new OssResult<>(true, data, null);
    }

    public static <T> OssResult<T> fail(OssError error) {
        return new OssResult<>(false, null, error);
    }

    public static <T> OssResult<T> fail(String code, String message) {
        return fail(OssError.local(code, message));
    }

    public boolean isOk() {
        return ok;
    }

    public boolean isFailure() {
        return !ok;
    }

    public T data() {
        return data;
    }

    public T value() {
        return data;
    }

    public OssError error() {
        return error;
    }

    public T orElse(T fallback) {
        return ok ? data : fallback;
    }

    public T orThrow() {
        if (ok) {
            return data;
        }
        throw new OssException(error);
    }

    public <R> OssResult<R> map(Function<? super T, ? extends R> mapper) {
        return ok ? OssResult.ok(mapper.apply(data)) : OssResult.fail(error);
    }
}
