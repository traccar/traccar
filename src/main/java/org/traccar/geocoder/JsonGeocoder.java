/*
 * Copyright 2015 - 2026 Anton Tananaev (anton@traccar.org)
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
package org.traccar.geocoder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.database.StatisticsManager;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.InvocationCallback;
import jakarta.ws.rs.core.Response;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.AbstractMap;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public abstract class JsonGeocoder implements Geocoder {

    private static final Logger LOGGER = LoggerFactory.getLogger(JsonGeocoder.class);
    private static final int MAX_RETRIES = 3;
    private static final long BASE_RETRY_DELAY_MS = 1000;
    private static final long MAX_RETRY_DELAY_MS = TimeUnit.MINUTES.toMillis(5);
    private static final ScheduledExecutorService RETRY_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "geocoder-retry");
                thread.setDaemon(true);
                return thread;
            });

    private final Client client;
    private final String url;
    private final AddressFormat addressFormat;
    private StatisticsManager statisticsManager;

    private Map<Map.Entry<Double, Double>, String> cache;

    public JsonGeocoder(Client client, String url, final int cacheSize, AddressFormat addressFormat) {
        this.client = client;
        this.url = url;
        this.addressFormat = addressFormat;
        if (cacheSize > 0) {
            this.cache = Collections.synchronizedMap(new LinkedHashMap<>() {
                @Override
                protected boolean removeEldestEntry(Map.Entry eldest) {
                    return size() > cacheSize;
                }
            });
        }
    }

    @Override
    public void setStatisticsManager(StatisticsManager statisticsManager) {
        this.statisticsManager = statisticsManager;
    }

    protected String readValue(JsonObject object, String key) {
        if (object != null && object.containsKey(key) && !object.isNull(key)) {
            JsonValue value = object.get(key);
            if (value.getValueType() == JsonValue.ValueType.STRING) {
                return ((JsonString) value).getString();
            }
        }
        return null;
    }

    protected JsonObject readObject(JsonObject object, String key) {
        if (object != null && object.containsKey(key) && !object.isNull(key)) {
            JsonValue value = object.get(key);
            if (value.getValueType() == JsonValue.ValueType.OBJECT) {
                return (JsonObject) value;
            }
        }
        return null;
    }

    protected JsonArray readArray(JsonObject object, String key) {
        if (object != null && object.containsKey(key) && !object.isNull(key)) {
            JsonValue value = object.get(key);
            if (value.getValueType() == JsonValue.ValueType.ARRAY) {
                return (JsonArray) value;
            }
        }
        return null;
    }

    private String handleResponse(
            double latitude, double longitude, JsonObject json, ReverseGeocoderCallback callback) {

        Address address = parseAddress(json);
        if (address != null) {
            String formattedAddress = addressFormat.format(address);
            if (cache != null) {
                cache.put(new AbstractMap.SimpleImmutableEntry<>(latitude, longitude), formattedAddress);
            }
            if (callback != null) {
                callback.onSuccess(formattedAddress);
            }
            return formattedAddress;
        } else {
            String msg = "Empty address. Error: " + parseError(json);
            if (callback != null) {
                callback.onFailure(new IllegalStateException(msg));
            } else {
                LOGGER.warn(msg);
            }
        }
        return null;
    }

    private boolean shouldRetry(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof WebApplicationException webApplicationException) {
                Response response = webApplicationException.getResponse();
                if (response != null) {
                    int status = response.getStatus();
                    if (status == 429 || status >= 500 && status < 600) {
                        return true;
                    }
                }
            }
            if (current instanceof ProcessingException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private long getRetryDelayMs(Throwable throwable, int retryCount) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof WebApplicationException webApplicationException) {
                Response response = webApplicationException.getResponse();
                if (response != null) {
                    String retryAfter = response.getHeaderString("Retry-After");
                    if (retryAfter != null) {
                        try {
                            long seconds = Long.parseLong(retryAfter);
                            return Math.min(TimeUnit.SECONDS.toMillis(Math.max(seconds, 0)), MAX_RETRY_DELAY_MS);
                        } catch (NumberFormatException ignored) {
                            try {
                                Instant retryAt = ZonedDateTime.parse(
                                        retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                                long delay = Duration.between(Instant.now(), retryAt).toMillis();
                                return Math.min(Math.max(delay, 0), MAX_RETRY_DELAY_MS);
                            } catch (DateTimeParseException ignoredDate) {
                                // Fall back to exponential backoff for an invalid Retry-After header.
                            }
                        }
                    }
                }
            }
            current = current.getCause();
        }
        return Math.min(BASE_RETRY_DELAY_MS * (1L << Math.min(retryCount, 4)), 30000);
    }

    private String getTargetUrl(double latitude, double longitude) {
        return String.format(url, latitude, longitude);
    }

    private JsonObject requestJson(double latitude, double longitude, int attempt) {
        var request = client.target(getTargetUrl(latitude, longitude)).request();
        try {
            return request.get(JsonObject.class);
        } catch (Exception e) {
            if (shouldRetry(e) && attempt < MAX_RETRIES) {
                long delay = getRetryDelayMs(e, attempt);
                LOGGER.warn("Geocoder temporarily unavailable (attempt {} of {}), retrying in {} ms",
                        attempt + 1, MAX_RETRIES + 1, delay, e);
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException interruptedException) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(interruptedException);
                }
                return requestJson(latitude, longitude, attempt + 1);
            }
            throw e;
        }
    }

    private void requestJsonAsync(
            double latitude, double longitude, ReverseGeocoderCallback callback, int attempt) {
        var request = client.target(getTargetUrl(latitude, longitude)).request();
        request.async().get(new InvocationCallback<JsonObject>() {
            @Override
            public void completed(JsonObject json) {
                handleResponse(latitude, longitude, json, callback);
            }

            @Override
            public void failed(Throwable throwable) {
                if (shouldRetry(throwable) && attempt < MAX_RETRIES) {
                    long delay = getRetryDelayMs(throwable, attempt);
                    LOGGER.warn("Geocoder temporarily unavailable (attempt {} of {}), retrying in {} ms",
                            attempt + 1, MAX_RETRIES + 1, delay, throwable);
                    RETRY_SCHEDULER.schedule(
                            () -> requestJsonAsync(latitude, longitude, callback, attempt + 1),
                            delay, TimeUnit.MILLISECONDS);
                    return;
                }
                callback.onFailure(throwable);
            }
        });
    }

    @Override
    public String getAddress(
            final double latitude, final double longitude, final ReverseGeocoderCallback callback) {

        if (cache != null) {
            String cachedAddress = cache.get(new AbstractMap.SimpleImmutableEntry<>(latitude, longitude));
            if (cachedAddress != null) {
                if (callback != null) {
                    callback.onSuccess(cachedAddress);
                }
                return cachedAddress;
            }
        }

        if (statisticsManager != null) {
            statisticsManager.registerGeocoderRequest();
        }

        if (callback != null) {
            requestJsonAsync(latitude, longitude, callback, 0);
        } else {
            try {
                return handleResponse(latitude, longitude, requestJson(latitude, longitude, 0), null);
            } catch (Exception e) {
                LOGGER.warn("Geocoder network error", e);
            }
        }
        return null;
    }

    public abstract Address parseAddress(JsonObject json);

    protected String parseError(JsonObject json) {
        return null;
    }

}
