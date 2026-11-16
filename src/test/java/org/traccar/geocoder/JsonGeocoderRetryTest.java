package org.traccar.geocoder;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.AsyncInvoker;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.InvocationCallback;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class JsonGeocoderRetryTest {

    @Test
    public void testRetryOnRateLimit() {
        Client client = mock(Client.class);
        WebTarget target = mock(WebTarget.class);
        Invocation.Builder request = mock(Invocation.Builder.class);

        when(client.target(anyString())).thenReturn(target);
        when(target.request()).thenReturn(request);
        when(request.get(JsonObject.class))
                .thenThrow(new WebApplicationException(Response.status(429).build()))
                .thenReturn(Json.createObjectBuilder().add("formattedAddress", "Test Street").build());

        JsonGeocoder geocoder = new JsonGeocoder(client, "http://example.com", 0, new AddressFormat("%f")) {
            @Override
            public Address parseAddress(JsonObject json) {
                Address address = new Address();
                address.setFormattedAddress(json.getString("formattedAddress", "Test Street"));
                return address;
            }
        };

        String address = geocoder.getAddress(12.34, 56.78, null);

        assertEquals("Test Street", address);
        verify(request, times(2)).get(JsonObject.class);
    }

    @Test
    public void testDoesNotRetryNonRateLimitClientError() {
        Client client = mock(Client.class);
        WebTarget target = mock(WebTarget.class);
        Invocation.Builder request = mock(Invocation.Builder.class);

        when(client.target(anyString())).thenReturn(target);
        when(target.request()).thenReturn(request);
        when(request.get(JsonObject.class))
                .thenThrow(new WebApplicationException(Response.status(400).build()));

        JsonGeocoder geocoder = createGeocoder(client);

        assertNull(geocoder.getAddress(12.34, 56.78, null));
        verify(request, times(1)).get(JsonObject.class);
    }

    @Test
    public void testStopsAfterMaximumRetries() {
        Client client = mock(Client.class);
        WebTarget target = mock(WebTarget.class);
        Invocation.Builder request = mock(Invocation.Builder.class);

        when(client.target(anyString())).thenReturn(target);
        when(target.request()).thenReturn(request);
        when(request.get(JsonObject.class))
                .thenThrow(new WebApplicationException(Response.status(429).build()));

        JsonGeocoder geocoder = createGeocoder(client);

        assertNull(geocoder.getAddress(12.34, 56.78, null));
        verify(request, times(4)).get(JsonObject.class);
    }

    @Test
    public void testRetriesRateLimitForAsyncRequest() throws InterruptedException {
        Client client = mock(Client.class);
        WebTarget target = mock(WebTarget.class);
        Invocation.Builder request = mock(Invocation.Builder.class);
        AsyncInvoker asyncInvoker = mock(AsyncInvoker.class);
        CountDownLatch completed = new CountDownLatch(1);

        when(client.target(anyString())).thenReturn(target);
        when(target.request()).thenReturn(request);
        when(request.async()).thenReturn(asyncInvoker);
        when(asyncInvoker.get(org.mockito.ArgumentMatchers.<InvocationCallback<JsonObject>>any()))
                .thenAnswer(invocation -> {
                    InvocationCallback<JsonObject> callback = invocation.getArgument(0);
                    callback.failed(new WebApplicationException(Response.status(429).build()));
                    return null;
                }).thenAnswer(invocation -> {
                    InvocationCallback<JsonObject> callback = invocation.getArgument(0);
                    callback.completed(Json.createObjectBuilder().add("formattedAddress", "Test Street").build());
                    return null;
                });

        JsonGeocoder geocoder = createGeocoder(client);
        geocoder.getAddress(12.34, 56.78, new Geocoder.ReverseGeocoderCallback() {
            @Override
            public void onSuccess(String address) {
                assertEquals("Test Street", address);
                completed.countDown();
            }

            @Override
            public void onFailure(Throwable error) {
                Assertions.fail(error);
            }
        });

        Assertions.assertTrue(completed.await(5, TimeUnit.SECONDS));
        verify(asyncInvoker, times(2)).get(org.mockito.ArgumentMatchers.<InvocationCallback<JsonObject>>any());
    }

    private JsonGeocoder createGeocoder(Client client) {
        return new JsonGeocoder(client, "http://example.com", 0, new AddressFormat("%f")) {
            @Override
            public Address parseAddress(JsonObject json) {
                Address address = new Address();
                address.setFormattedAddress(json.getString("formattedAddress", "Test Street"));
                return address;
            }
        };
    }
}
