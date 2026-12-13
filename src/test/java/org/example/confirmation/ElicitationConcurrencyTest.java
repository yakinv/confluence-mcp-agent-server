package org.example.confirmation;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies the shared {@link Semaphore} limit on simultaneously pending
 * confirmations (design section 7.3): non-blocking {@code tryAcquire()},
 * immediate fail-closed rejection when the limit is exhausted, no queueing,
 * and permit release on success, failure and timeout.
 *
 * <p>All scenarios are deterministic: overlap is synchronized with
 * {@link CountDownLatch}, never with {@code Thread.sleep}.</p>
 */
class ElicitationConcurrencyTest {

    private static final class FakeTransport implements ElicitationTransport {
        private boolean supported = true;
        private McpSchema.ElicitResult result;
        private RuntimeException exception;
        private int createElicitationCalls;

        /** Optional hook invoked while the slot is held (for overlap tests). */
        private Runnable onEnter;

        @Override
        public boolean supportsFormElicitation() {
            return supported;
        }

        @Override
        public McpSchema.ElicitResult createElicitation(
                McpSchema.ElicitFormRequest request
        ) {
            createElicitationCalls++;

            if (onEnter != null) {
                onEnter.run();
            }

            if (exception != null) {
                throw exception;
            }

            return result;
        }
    }

    private static ConfirmationRequest request() {
        return new ConfirmationRequest(
                "update_document_status",
                "123",
                "Тестовая страница",
                "SPACE",
                "review",
                "approved",
                "Причина перехода",
                5,
                new PublicationTarget("TARGET", "456"),
                List.of("версия будет зафиксирована"),
                List.of(new ConfirmationField(
                        "decision",
                        "Подтвердить операцию?",
                        "string",
                        true,
                        List.of("confirm", "decline")
                ))
        );
    }

    private static McpSchema.ElicitResult acceptConfirm() {
        return new McpSchema.ElicitResult(
                McpSchema.ElicitResult.Action.ACCEPT,
                Map.of("decision", "confirm"),
                null
        );
    }

    @Test
    void acquiresPermitAndSucceedsWhenSlotIsFree() {
        Semaphore semaphore = new Semaphore(1);
        FakeTransport transport = new FakeTransport();
        transport.result = acceptConfirm();

        ElicitationConfirmationProvider provider =
                new ElicitationConfirmationProvider(transport, semaphore);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMED, result.outcome());
        assertEquals(1, transport.createElicitationCalls);
        assertEquals(
                1,
                semaphore.availablePermits(),
                "permit must be released after success"
        );
    }

    @Test
    void exhaustedLimitRejectsImmediatelyWithoutCallingTransport()
            throws Exception {
        Semaphore semaphore = new Semaphore(1);
        semaphore.acquire();

        FakeTransport transport = new FakeTransport();
        transport.result = acceptConfirm();

        ElicitationConfirmationProvider provider =
                new ElicitationConfirmationProvider(transport, semaphore);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(
                ConfirmationOutcome.CONFIRMATION_UNAVAILABLE,
                result.outcome()
        );
        assertEquals(0, transport.createElicitationCalls);
        assertTrue(result.content().isEmpty());
        assertFalse(result.isConfirmed());

        // The slot we occupied is still held: the provider did not take it.
        assertEquals(0, semaphore.availablePermits());
    }

    @Test
    void exhaustedLimitDoesNotWaitForThePermit() throws Exception {
        Semaphore semaphore = new Semaphore(1);
        semaphore.acquire();

        FakeTransport transport = new FakeTransport();
        transport.result = acceptConfirm();

        ElicitationConfirmationProvider provider =
                new ElicitationConfirmationProvider(transport, semaphore);

        AtomicReference<ConfirmationResult> outcome = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        Thread worker = new Thread(() -> {
            try {
                outcome.set(provider.confirm(request()));
            } finally {
                done.countDown();
            }
        });

        worker.start();

        assertTrue(
                done.await(2, TimeUnit.SECONDS),
                "confirm() must return immediately, not wait for the permit"
        );

        assertEquals(
                ConfirmationOutcome.CONFIRMATION_UNAVAILABLE,
                outcome.get().outcome()
        );
        assertEquals(0, transport.createElicitationCalls);
    }

    @Test
    void releasesPermitAfterSuccess() {
        Semaphore semaphore = new Semaphore(1);
        FakeTransport transport = new FakeTransport();
        transport.result = acceptConfirm();

        ElicitationConfirmationProvider provider =
                new ElicitationConfirmationProvider(transport, semaphore);

        provider.confirm(request());

        assertEquals(1, semaphore.availablePermits());
    }

    @Test
    void releasesPermitAfterTransportException() {
        Semaphore semaphore = new Semaphore(1);
        FakeTransport transport = new FakeTransport();
        transport.exception = new RuntimeException("session closed");

        ElicitationConfirmationProvider provider =
                new ElicitationConfirmationProvider(transport, semaphore);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(
                ConfirmationOutcome.CONFIRMATION_FAILED,
                result.outcome()
        );
        assertEquals(
                1,
                semaphore.availablePermits(),
                "permit must be released after failure"
        );
    }

    @Test
    void releasesPermitAfterTimeout() {
        Semaphore semaphore = new Semaphore(1);
        FakeTransport transport = new FakeTransport();
        transport.exception = new ElicitationTimeoutException(
                new java.util.concurrent.TimeoutException(
                        "Did not observe any item"
                )
        );

        ElicitationConfirmationProvider provider =
                new ElicitationConfirmationProvider(transport, semaphore);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(
                ConfirmationOutcome.CONFIRMATION_TIMEOUT,
                result.outcome()
        );
        assertEquals(
                1,
                semaphore.availablePermits(),
                "permit must be released after timeout"
        );
    }

    @Test
    void oneSharedSemaphoreLimitsAllProviders() throws Exception {
        Semaphore semaphore = new Semaphore(1);

        CountDownLatch p1Holding = new CountDownLatch(1);
        CountDownLatch releaseP1 = new CountDownLatch(1);

        FakeTransport t1 = new FakeTransport();
        t1.result = acceptConfirm();
        t1.onEnter = () -> {
            p1Holding.countDown();
            try {
                releaseP1.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        FakeTransport t2 = new FakeTransport();
        t2.result = acceptConfirm();

        ElicitationConfirmationProvider p1 =
                new ElicitationConfirmationProvider(t1, semaphore);
        ElicitationConfirmationProvider p2 =
                new ElicitationConfirmationProvider(t2, semaphore);

        AtomicReference<ConfirmationResult> r1 = new AtomicReference<>();

        Thread thread = new Thread(() -> r1.set(p1.confirm(request())));
        thread.start();

        try {
            assertTrue(
                    p1Holding.await(5, TimeUnit.SECONDS),
                    "p1 must hold the shared slot"
            );

            // While p1 holds the only shared slot, p2 must be rejected
            // even though it is a different provider instance.
            ConfirmationResult r2 = p2.confirm(request());

            assertEquals(
                    ConfirmationOutcome.CONFIRMATION_UNAVAILABLE,
                    r2.outcome()
            );
            assertEquals(0, t2.createElicitationCalls);
        } finally {
            releaseP1.countDown();
            thread.join(5000);
        }

        assertFalse(thread.isAlive(), "p1 must finish");
        assertEquals(
                ConfirmationOutcome.CONFIRMED,
                r1.get().outcome()
        );
        assertEquals(
                1,
                semaphore.availablePermits(),
                "permit must be released"
        );
    }

    @Test
    void concurrentCallsNeverExceedTheSharedLimit() throws Exception {
        int limit = 2;
        int threads = 4;

        Semaphore semaphore = new Semaphore(limit);

        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxInFlight = new AtomicInteger();

        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch limitReached = new CountDownLatch(1);
        CountDownLatch rejectedCalls = new CountDownLatch(threads - limit);
        CountDownLatch releaseAll = new CountDownLatch(1);

        Runnable onEnter = () -> {
            int now = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(now, Math::max);

            if (now >= limit) {
                limitReached.countDown();
            }

            try {
                // Keep the permit occupied until the main test thread
                // has observed all excess calls being rejected.
                releaseAll.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                inFlight.decrementAndGet();
            }
        };

        Thread[] workers = new Thread[threads];

        @SuppressWarnings("unchecked")
        AtomicReference<ConfirmationResult>[] outcomes =
                new AtomicReference[threads];

        for (int i = 0; i < threads; i++) {
            FakeTransport transport = new FakeTransport();
            transport.result = acceptConfirm();
            transport.onEnter = onEnter;

            ElicitationConfirmationProvider provider =
                    new ElicitationConfirmationProvider(
                            transport,
                            semaphore
                    );

            final int index = i;
            outcomes[index] = new AtomicReference<>();

            workers[index] = new Thread(() -> {
                try {
                    startGate.await();

                    ConfirmationResult result = provider.confirm(request());
                    outcomes[index].set(result);

                    if (result.outcome()
                            == ConfirmationOutcome.CONFIRMATION_UNAVAILABLE) {
                        rejectedCalls.countDown();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        for (Thread worker : workers) {
            worker.start();
        }

        try {
            // Release all workers. The admitted workers will hold their
            // permits inside onEnter; excess workers must be rejected.
            startGate.countDown();

            assertTrue(
                    limitReached.await(5, TimeUnit.SECONDS),
                    "the shared limit must be reached"
            );

            // Critical synchronization: do not release admitted workers
            // until every excess caller has actually been rejected.
            assertTrue(
                    rejectedCalls.await(5, TimeUnit.SECONDS),
                    "excess concurrent calls must be rejected while all permits are held"
            );
        } finally {
            // Always release admitted workers, including on assertion failure.
            releaseAll.countDown();

            for (Thread worker : workers) {
                worker.join(5000);
            }
        }

        for (Thread worker : workers) {
            assertFalse(worker.isAlive(), "worker must finish");
        }

        assertTrue(
                maxInFlight.get() <= limit,
                "at most " + limit
                        + " confirmations may be in flight, was "
                        + maxInFlight.get()
        );

        int confirmed = 0;
        int rejected = 0;

        for (int i = 0; i < threads; i++) {
            ConfirmationResult result = outcomes[i].get();

            assertNotNull(result, "every worker must produce a result");

            if (result.outcome() == ConfirmationOutcome.CONFIRMED) {
                confirmed++;
            } else {
                assertEquals(
                        ConfirmationOutcome.CONFIRMATION_UNAVAILABLE,
                        result.outcome()
                );
                rejected++;
            }
        }

        assertEquals(
                limit,
                confirmed,
                "exactly the calls fitting the limit must be confirmed"
        );
        assertEquals(
                threads - limit,
                rejected,
                "all excess concurrent calls must be rejected"
        );
        assertEquals(
                limit,
                semaphore.availablePermits(),
                "all permits must be released"
        );
    }
}