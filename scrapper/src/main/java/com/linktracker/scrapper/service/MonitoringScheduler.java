package com.linktracker.scrapper.service;

import com.linktracker.scrapper.dto.monitoring.MonitoringSource;
import com.linktracker.scrapper.exception.InternalApiException;
import com.linktracker.scrapper.exception.ProviderException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "monitoring.schedule.enabled", havingValue = "true")
public class MonitoringScheduler {
    private static final Logger log = LoggerFactory.getLogger(MonitoringScheduler.class);
    private final SourceCheckService checks;
    private final int pageSize;
    private final ThreadPoolExecutor workers;
    private final MeterRegistry metrics;
    private final ConcurrentHashMap<String, Instant> providerBackoff = new ConcurrentHashMap<>();
    private long cursor;

    public MonitoringScheduler(SourceCheckService checks, MeterRegistry metrics,
            @Value("${monitoring.schedule.parallelism:4}") int parallelism,
            @Value("${monitoring.schedule.page-size:20}") int pageSize) {
        if (parallelism < 1 || parallelism > 16 || pageSize < 1 || pageSize > 100) {
            throw new IllegalArgumentException("Invalid monitoring worker settings");
        }
        this.checks = checks;
        this.metrics = metrics;
        this.pageSize = pageSize;
        workers = (ThreadPoolExecutor) Executors.newFixedThreadPool(parallelism);
        metrics.gauge("monitoring.check.active", workers, ThreadPoolExecutor::getActiveCount);
        metrics.gauge("monitoring.check.queued", workers, pool -> pool.getQueue().size());
    }

    @Scheduled(fixedDelayString = "${monitoring.schedule.delay:15s}", initialDelayString = "${monitoring.schedule.initial-delay:5s}")
    public void run() throws InterruptedException {
        Instant started = Instant.now();
        MonitoringSource[] page;
        try {
            page = checks.catalog(cursor, pageSize);
        } catch (InternalApiException exception) {
            log.warn("Could not load monitoring catalog: {}", exception.status());
            return;
        }
        var results = workers.invokeAll(Arrays.stream(page).<java.util.concurrent.Callable<Void>>map(source -> () -> {
            check(source);
            return null;
        }).toList());
        for (var result : results) {
            try {
                result.get();
            } catch (java.util.concurrent.ExecutionException exception) {
                log.error("Unexpected monitoring worker error: {}", exception.getCause().getClass().getSimpleName());
            }
        }
        cursor = page.length < pageSize ? 0 : page[page.length - 1].sourceId();
        if (page.length > 0) log.debug("Monitoring page: {} sources in {} ms", page.length,
                Duration.between(started, Instant.now()).toMillis());
    }

    private void check(MonitoringSource source) {
        if (Instant.now().isBefore(providerBackoff.getOrDefault(source.type(), Instant.EPOCH))) return;
        var timer = Timer.start(metrics);
        String result = "worker_error";
        try {
            checks.check(source.sourceId());
            result = "success";
        } catch (ProviderException exception) {
            result = "provider_error";
            if (exception.status() == 429 || exception.retryAfter() > 0) {
                Instant until = Instant.now().plusSeconds(Math.min(86400, Math.max(15, exception.retryAfter())));
                providerBackoff.merge(source.type(), until, (first, second) -> first.isAfter(second) ? first : second);
            }
            log.warn("Monitoring provider check failed: {} {}", source.type(), exception.code());
        } catch (InternalApiException exception) {
            result = exception.status() == 404 || exception.status() == 409 ? "skipped" : "internal_error";
            if (exception.status() != 404 && exception.status() != 409) {
                log.warn("Monitoring check could not finish: {} {}", source.type(), exception.status());
            }
        } finally {
            String provider = switch (source.type()) {
                case "GITHUB", "GITLAB", "STACK_OVERFLOW" -> source.type();
                default -> "other";
            };
            timer.stop(metrics.timer("monitoring.check.duration", "provider", provider, "result", result));
        }
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }
}
