/*
 * Copyright 2026 TEDI Elite / Client Customization
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.traccar.protocol;

import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.TimeoutException;

record ForwardingResult(String status, Integer responseCode, String responseMessage, String errorMessage) {

    static ForwardingResult success(Integer responseCode, String responseMessage) {
        return new ForwardingResult("SUCCESS", responseCode, responseMessage, null);
    }

    static ForwardingResult skipped(String message) {
        return new ForwardingResult("SKIPPED", null, message, null);
    }

    static ForwardingResult failed(Throwable error) {
        return new ForwardingResult(
                isTimeout(error) ? "TIMEOUT" : "FAILED", null, null,
                error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName());
    }

    static ForwardingResult httpResponse(int statusCode, String message) {
        String status = statusCode >= 200 && statusCode < 300 ? "SUCCESS" : "FAILED";
        String error = status.equals("FAILED") ? "HTTP " + statusCode : null;
        return new ForwardingResult(status, statusCode, message, error);
    }

    private static boolean isTimeout(Throwable error) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = error; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof TimeoutException || cause instanceof SocketTimeoutException
                    || cause.getClass().getSimpleName().contains("Timeout")) {
                return true;
            }
        }
        return false;
    }
}
