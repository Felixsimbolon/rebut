package io.github.felixsimbolon.rebut.gateway.waitingroom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerResponse;

class OrderHealthTest {

    private final RoomStore store = mock(RoomStore.class);
    private final OrderHealth health = new OrderHealth(store, new WaitingRoomProperties(Duration.ofSeconds(1), 10,
            Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(5), Duration.ofSeconds(2),
            Duration.ofSeconds(5), Duration.ofSeconds(2), 5, 1000, DataSize.ofKilobytes(16), Duration.ofSeconds(5),
            null, 2, 10, 1, 100, Duration.ofSeconds(1), 0.05));

    @Test
    void onlyServerErrorsAndCallsWithNoAnswerCountAsFailures() throws Exception {
        forward(request -> ServerResponse.status(HttpStatus.ACCEPTED).build());
        forward(request -> ServerResponse.status(HttpStatus.CONFLICT).build());
        forward(request -> ServerResponse.status(HttpStatus.INTERNAL_SERVER_ERROR).build());
        assertThatThrownBy(() -> forward(request -> {
            throw new ResourceAccessException("timed out", new HttpTimeoutException("request timed out"));
        })).isInstanceOf(ResourceAccessException.class);
        assertThatThrownBy(() -> forward(request -> {
            throw new ResourceAccessException("refused", new IOException("Connection refused"));
        })).isInstanceOf(ResourceAccessException.class);

        health.flush();

        ArgumentCaptor<OrderWindow> flushed = ArgumentCaptor.forClass(OrderWindow.class);
        verify(store).addHealth(flushed.capture(), any());
        assertThat(flushed.getValue().samples()).isEqualTo(5);
        assertThat(flushed.getValue().errors()).isEqualTo(3);
    }

    @Test
    void aWindowWithoutOrdersIsNotWritten() {
        health.flush();

        verify(store, never()).addHealth(any(), any());
    }

    @Test
    void aRedisFailureWhileFlushingIsDroppedAndTheCountsStartAgain() throws Exception {
        doThrow(new IllegalStateException("redis is away")).when(store).addHealth(any(), any());
        forward(request -> ServerResponse.ok().build());

        health.flush();
        health.flush();

        verify(store).addHealth(any(), any());
    }

    private void forward(HandlerFunction<ServerResponse> order) throws Exception {
        health.measure().filter(null, order);
    }
}
