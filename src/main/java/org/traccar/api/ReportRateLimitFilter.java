/*
 * Copyright 2026 Anton Tananaev (anton@traccar.org)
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
package org.traccar.api;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.traccar.api.security.UserPrincipal;
import org.traccar.config.Config;
import org.traccar.config.Keys;

import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Singleton
@Priority(Priorities.AUTHORIZATION)
public class ReportRateLimitFilter implements ContainerRequestFilter {

    private final List<Bandwidth> limits = new ArrayList<>();
    private final LoadingCache<Long, Bucket> buckets;

    @Inject
    public ReportRateLimitFilter(Config config) {
        addLimit(config.getInteger(Keys.REPORT_RATE_LIMIT_MINUTE), Duration.ofMinutes(1));
        addLimit(config.getInteger(Keys.REPORT_RATE_LIMIT_HOUR), Duration.ofHours(1));
        addLimit(config.getInteger(Keys.REPORT_RATE_LIMIT_DAY), Duration.ofDays(1));
        buckets = CacheBuilder.newBuilder().expireAfterAccess(Duration.ofDays(1)).build(CacheLoader.from(() -> {
            var builder = Bucket.builder().withNanosecondPrecision();
            limits.forEach(builder::addLimit);
            return builder.build();
        }));
    }

    private void addLimit(int capacity, Duration period) {
        if (capacity > 0) {
            limits.add(Bandwidth.builder().capacity(capacity).refillGreedy(capacity, period).build());
        }
    }

    @Override
    public void filter(ContainerRequestContext request) {
        var query = request.getUriInfo().getQueryParameters();
        if (!limits.isEmpty() && !request.getMethod().equals("OPTIONS")
                && query.containsKey("from") && query.containsKey("to")
                && request.getSecurityContext().getUserPrincipal() instanceof UserPrincipal principal) {
            var probe = buckets.getUnchecked(principal.getUserId()).tryConsumeAndReturnRemaining(1);
            if (!probe.isConsumed()) {
                long retryAfter = Math.ceilDiv(probe.getNanosToWaitForRefill(), TimeUnit.SECONDS.toNanos(1));
                request.abortWith(Response
                        .status(Response.Status.TOO_MANY_REQUESTS)
                        .type(MediaType.TEXT_PLAIN)
                        .header(HttpHeaders.RETRY_AFTER, retryAfter)
                        .entity("Report rate limit exceeded").build());
            }
        }
    }

}
