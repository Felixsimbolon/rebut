package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ConcurrencyTests extends BankTestBase {

    private static final int THREADS = 64;

    @Test
    void manyThreadsPostingTheSameKeyProduceOneRecordAndOneCreation() throws Exception {
        List<Integer> statuses = postTogether(i -> charge("same-key", 150000, "tok_ok").getResponse().getStatus());

        assertThat(store.all()).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == HttpStatus.CREATED.value()).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == HttpStatus.OK.value()).hasSize(THREADS - 1);
    }

    @Test
    void manyThreadsPostingTheSameKeyWithDifferentAmountsProduceOneRecord() throws Exception {
        List<Integer> statuses = postTogether(i -> charge("same-key", 1000 + i, "tok_ok").getResponse().getStatus());

        assertThat(store.all()).hasSize(1);
        long created = statuses.stream().filter(s -> s == HttpStatus.CREATED.value()).count();
        assertThat(created).isEqualTo(1);
        assertThat(statuses).allMatch(s -> s == HttpStatus.CREATED.value()
                || s == HttpStatus.OK.value() || s == HttpStatus.CONFLICT.value());
    }

    @Test
    void differentKeysAreAllRecorded() throws Exception {
        postTogether(i -> charge("key-" + i, 150000, "tok_ok").getResponse().getStatus());

        assertThat(store.all()).hasSize(THREADS);
    }

    private interface Call {
        int run(int index);
    }

    private List<Integer> postTogether(Call call) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.run(index);
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
            return statuses;
        }
    }
}
