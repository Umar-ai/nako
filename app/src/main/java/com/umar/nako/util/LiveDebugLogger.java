package com.umar.nako.util;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.BuildConfig;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Debug-only diagnostic logger for Gemini Live voice sessions (tag {@code "LiveDebug"}).
 * All methods are no-ops in release builds ({@code BuildConfig.DEBUG == false}).
 */
public final class LiveDebugLogger {

    public static final String TAG = "LiveDebug";

    private LiveDebugLogger() {
    }

    public static boolean isEnabled() {
        return BuildConfig.DEBUG;
    }

    public static void d(@NonNull String message) {
        if (!BuildConfig.DEBUG) {
            return;
        }
        Log.d(TAG, message);
    }

    public static void w(@NonNull String message) {
        if (!BuildConfig.DEBUG) {
            return;
        }
        Log.w(TAG, message);
    }

    public static void w(@NonNull String message, @Nullable Throwable throwable) {
        if (!BuildConfig.DEBUG) {
            return;
        }
        if (throwable != null) {
            Log.w(TAG, message + " | causes=" + formatThrowableChain(throwable), throwable);
        } else {
            Log.w(TAG, message);
        }
    }

    public static void e(@NonNull String message, @Nullable Throwable throwable) {
        if (!BuildConfig.DEBUG) {
            return;
        }
        if (throwable != null) {
            Log.e(TAG, message + " | causes=" + formatThrowableChain(throwable), throwable);
        } else {
            Log.e(TAG, message);
        }
    }

    /**
     * Formats the full exception class and message chain so nested Ktor / OkHttp / FirebaseAI
     * causes are always visible in a single log line alongside the stack trace.
     */
    @NonNull
    public static String formatThrowableChain(@Nullable Throwable t) {
        if (t == null) {
            return "(none)";
        }
        StringBuilder sb = new StringBuilder();
        Throwable curr = t;
        int depth = 0;
        while (curr != null && depth < 8) {
            if (depth > 0) {
                sb.append(" -> ");
            }
            sb.append(curr.getClass().getName())
                    .append(": ")
                    .append(curr.getMessage() != null ? curr.getMessage() : "(no message)");
            Throwable next = curr.getCause();
            if (next == curr) {
                break;
            }
            curr = next;
            depth++;
        }
        return sb.toString();
    }

    /**
     * Best-effort extraction of the underlying Ktor/OkHttp WebSocket close code and reason from
     * {@code LiveSessionFutures} or a connection exception, used strictly in debug builds.
     */
    @NonNull
    public static String inspectCloseDetails(@Nullable Object sessionFutures, @Nullable Throwable error) {
        if (!BuildConfig.DEBUG) {
            return "";
        }
        StringBuilder details = new StringBuilder();

        // 1. Inspect completed Deferred<CloseReason?> on underlying Ktor DefaultClientWebSocketSession.
        if (sessionFutures != null) {
            try {
                Field liveSessionField = findField(sessionFutures.getClass(), "session");
                if (liveSessionField != null) {
                    liveSessionField.setAccessible(true);
                    Object liveSession = liveSessionField.get(sessionFutures);
                    if (liveSession != null) {
                        Field wsField = findField(liveSession.getClass(), "session");
                        if (wsField != null) {
                            wsField.setAccessible(true);
                            Object ktorWs = wsField.get(liveSession);
                            if (ktorWs != null) {
                                Method getCloseReason = ktorWs.getClass().getMethod("getCloseReason");
                                Object deferred = getCloseReason.invoke(ktorWs);
                                if (deferred != null) {
                                    Method isCompleted = deferred.getClass().getMethod("isCompleted");
                                    Boolean completed = (Boolean) isCompleted.invoke(deferred);
                                    if (Boolean.TRUE.equals(completed)) {
                                        Method getCompleted = deferred.getClass().getMethod("getCompleted");
                                        Object closeReason = getCompleted.invoke(deferred);
                                        if (closeReason != null) {
                                            Method getCode = closeReason.getClass().getMethod("getCode");
                                            Method getMessage = closeReason.getClass().getMethod("getMessage");
                                            Object code = getCode.invoke(closeReason);
                                            Object msg = getMessage.invoke(closeReason);
                                            details.append("wsCloseCode=").append(code)
                                                    .append(", wsCloseReason=\"").append(msg).append("\"");
                                        } else {
                                            details.append("wsCloseReason=null (closed without close frame)");
                                        }
                                    } else {
                                        details.append("wsCloseFrame=pending/not-received");
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable reflectionIgnored) {
                details.append("wsCloseInspect=unavailable(")
                        .append(reflectionIgnored.getClass().getSimpleName())
                        .append(")");
            }
        }

        // 2. Append any exception message/cause details.
        if (error != null) {
            if (details.length() > 0) {
                details.append(" | ");
            }
            details.append("exception=").append(formatThrowableChain(error));
        }

        return details.length() > 0 ? details.toString() : "wsCloseCode=1000 (normal client close)";
    }

    @Nullable
    private static Field findField(@NonNull Class<?> clazz, @NonNull String fieldName) {
        Class<?> curr = clazz;
        while (curr != null && curr != Object.class) {
            try {
                return curr.getDeclaredField(fieldName);
            } catch (NoSuchFieldException ignored) {
                curr = curr.getSuperclass();
            }
        }
        return null;
    }
}
